# Events and extension boundaries

Classic events use core interfaces and platform-specific implementations. Depend on the actual platform event class when registering a listener; a core interface is not itself a Bukkit `Event`. Folia has the mirrored Bukkit event classes with its own runtime threading constraints.

| Core contract | Purpose | Important boundary |
| --- | --- | --- |
| `FastLoginPreLoginEvent` | Observe username/source/profile before online-mode routing actions | Not authentication proof; no generic cancellable contract |
| `FastLoginAutoLoginEvent` | Intercept applicable forced auto-login | Cancellable; not a universal event for every registration/early AuthMe/Fabric path |
| `FastLoginPremiumToggleEvent` | Observe list-state changes and reason | A change notification, not a new trusted identity |
| `FastLoginAntiBotEvent` | Intercept a connection-limit rejection | Cancellation permits continuation; listeners can weaken admission protection |

Implementations live in each platform's `event` package. Events can fire asynchronously; follow the platform's threading and scheduling requirements when using its APIs.

## Integrating authentication

`AuthPlugin` and related interfaces expose account queries and login actions. Integrations must distinguish read failure from an absent account, check ownership and confirm the authentication plugin's action result.

Custom management tools should use authorized operations and preserve account-owner consent and password protection, rather than bypassing them with direct database edits.

### Attaching your own auth plugin

Register your hook through `FastLoginProviderRegistry`. Registration is accepted until FastLoginPlus finishes selecting its authentication provider: on a backend that is the built-in provider selection shortly after enable, on a proxy the end of the startup window. Declare the dependency and register from `onEnable` (a registration that arrives before FastLoginPlus is enabled is held and applied once its core exists):

```java
// plugin.yml: depend: [FastLoginPlus]
FastLoginProviderRegistry.RegistrationResult result =
        FastLoginProviderRegistry.register(new MyAuthHook(this));
```

The result reports exactly what happened:

| Result | Meaning |
| --- | --- |
| `ACCEPTED` | The hook is installed and takes precedence over the built-in providers; the skipped ones are listed in the startup log |
| `ALREADY_SET` | A hook is already registered or selected; the call changed nothing |
| `TOO_LATE` | Provider selection has finished; the call changed nothing |
| `INVALID` | The hook was null |

Only the first registration is accepted; later calls report `ALREADY_SET` and never replace an installed hook. The legacy `FastLoginCore#setAuthPluginHook` still works but is deprecated: it reports no result, so prefer the registry.

The interfaces ship inside the Bukkit, Folia, BungeeCord and Velocity jars. The Fabric build has no such interfaces; it integrates EasyAuth directly. To compile against them, use the Modrinth Maven repository and pick the coordinate for your platform:

```groovy
repositories { maven { url = "https://api.modrinth.com/maven" } }
dependencies { compileOnly "maven.modrinth:fastloginplus:<version>-bukkit" }
```

Replace `-bukkit` with `-folia`, `-bungee` or `-velocity` for other platforms. Versions published before platform suffixes existed (up to and including `1.2.0-e93697c`) cannot be targeted by platform: copy the version id from the Modrinth version page and use `maven.modrinth:fastloginplus:<version-id>`, or compile against the jar from the GitHub releases instead. In every case, pin the exact version you built against.

{% hint style="warning" %}
The extension interfaces follow an additive-only rule (method signatures and existing semantics never change, result values are only added), so compatibility does not depend on a version check. If your plugin is disabled or reloaded, FLP stops authenticating until the server restarts.
{% endhint %}

`AuthPlugin` has three required methods:

| Method | Contract |
| --- | --- |
| `forceLogin(player)` | The player must be authenticated when it returns. `true` sends the auto-login message and records consent. |
| `forceRegister(player, password)` | Store that exact password before returning `true`; the generated-password message is sent immediately afterwards. Announce it only when the account really holds it, which is what `notifyGeneratedPassword` controls. |
| `isRegistered(name)` | Throw when the account cannot be read. `false` means "no account" and makes the name eligible for automatic registration. |

The two login actions run on an asynchronous join task. Account queries can also run before the player joins, through `inspectAccount`, so do not require a `Player` there and keep the read short.

`forceLogin` and `forceRegister` may return `false` and still count as successful when `isAuthenticated(player)` reports an authenticated player. Keep that method truthful: it decides whether consent is recorded, while the return value decides what the player is told.

`inspectAccount` defaults to `isRegistered`. Override it only when the auth plugin creates accounts owned by a verified premium identity that have no usable password, and report `PREMIUM_OWNED` for them. It changes two decisions. With auto-login enabled, a verified connection without consent logs in without a password instead of keeping the password flow. An unverified connection to such an account is rejected regardless of consent. Reporting it for an account that does have a working password removes that player's way back in after an operator switches the name to cracked.

Bedrock pre-join handling is separate. The proxy's Bedrock path only engages when the hook also implements `PreLoginAuthPlugin`, which adds name-based registration, a registration fingerprint and a pre-join force login.

The hook follows the account store. An auth plugin that lives on a backend server registers on that server's FastLoginPlus; a proxy-native auth plugin (like BungeeAuth) registers on the proxy's FastLoginPlus, where the window closes at the end of the proxy startup. On a network where each server keeps its own account store, install the backend plugin on each of them.

## Protocol changes

Change the shared `protocol` contracts and test both Velocity and Fabric's generated copy. Validate origin, freshness, name/UUID/connection association, policy completeness and duplicate handling. A plugin message is not inherently authenticated because it used an FLP channel name. Preserve the established `fastloginplus:force` format unless a separately designed compatible migration is authorized.

Fabric's internal gate/bridge is not an advertised stable public event API. Do not promise parity with classic plugin events or wire out-of-tree mods to reflective internals without a defined compatibility contract.

Before changing an integration, see [build and contribute](build.md) and [login flow](../LOGIN-FLOW.md), and add or adjust tests for the behavior affected.
