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

A backend picks its auth provider 5 ticks after it enables, which leaves a dependent plugin a window to register a hook before the built-in providers are considered. Declare the dependency and set the hook in `onEnable`:

```java
// plugin.yml: depend: [FastLoginPlus]
FastLoginBukkit flp = JavaPlugin.getPlugin(FastLoginBukkit.class);
flp.getCore().setAuthPluginHook(new MyAuthHook(this));
```

Only the first hook set in that window is accepted. Once the provider is selected the slot is closed: later calls log a warning and are ignored. The hook takes precedence over the built-in providers, and the skipped ones are listed in the startup log.

{% hint style="warning" %}
This is not a published API. Compile against the FastLoginPlus jar and pin the version you built against; the interface can change between releases. If your plugin is disabled or reloaded, FLP stops authenticating until the server restarts.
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

There is no proxy-side hook. On a network, install the backend plugin on each server that runs its own account store.

## Protocol changes

Change the shared `protocol` contracts and test both Velocity and Fabric's generated copy. Validate origin, freshness, name/UUID/connection association, policy completeness and duplicate handling. A plugin message is not inherently authenticated because it used an FLP channel name. Preserve the established `fastloginplus:force` format unless a separately designed compatible migration is authorized.

Fabric's internal gate/bridge is not an advertised stable public event API. Do not promise parity with classic plugin events or wire out-of-tree mods to reflective internals without a defined compatibility contract.

Before changing an integration, see [build and contribute](build.md) and [login flow](../LOGIN-FLOW.md), and add or adjust tests for the behavior affected.
