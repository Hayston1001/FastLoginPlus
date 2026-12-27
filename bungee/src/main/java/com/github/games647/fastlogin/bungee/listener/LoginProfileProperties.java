/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee.listener;

import com.github.games647.fastlogin.core.shared.ForwardingAttributes;
import com.github.games647.fastlogin.protocol.IdentityClaim;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.function.Consumer;
import java.util.UUID;

/**
 * Shape-independent access to the property array of a BungeeCord login profile
 * ({@code net.md_5.bungee.connection.LoginResult}).
 *
 * <p><b>Why this is reflective instead of a typed call.</b> BungeeCord #3855 (2025-07-14,
 * "Create protocol sub-packages data &amp; util") moved the element type of that array from
 * {@code net.md_5.bungee.protocol.Property} to {@code net.md_5.bungee.protocol.data.Property}
 * while this module compiles against a 2024 artifact. A call site compiled against the old
 * shape therefore fails to link on every proxy build released since — and, because the old
 * reference sat in a field initialiser, the failure was not limited to the feature that used
 * it: constructing the listener threw {@code NoClassDefFoundError} and took the whole plugin
 * down. Both shapes are still in the wild (Waterfall and pre-2025 BungeeCord
 * builds have the old one), so neither a typed old call nor a typed new call is correct.</p>
 *
 * <p>Everything here goes through the {@code properties} field: its declared type tells us
 * which {@code Property} class this build uses, and the replacement array is built from that
 * type. Property instances are created with the two-argument constructor, which both shapes
 * provide (the signature stays unset, which is what an unsigned property means).</p>
 *
 * <p>Every entry point reports failure through the given reporter instead of throwing: the
 * proxy continues the login on an unsupported shape. Backends may still refuse an unsigned
 * premium UUID when its authenticated identity claim could not be attached.</p>
 */
final class LoginProfileProperties {

    /** Name of the {@code LoginResult} field holding the properties. */
    private static final String PROPERTIES_FIELD = "properties";

    private static final String NAME_GETTER = "getName";

    private LoginProfileProperties() {
    }

    static boolean attachIdentity(Object profile, IdentityClaim claim, String proxyId,
                                  Consumer<Throwable> onFailure) {
        return attachIdentity(profile, claim, proxyId, null, onFailure);
    }

    static boolean attachIdentity(Object profile, IdentityClaim claim, String proxyId,
                                  com.github.games647.fastlogin.protocol.ClaimKeys keys,
                                  Consumer<Throwable> onFailure) {
        try {
            if (profile == null) {
                throw new IllegalStateException("Missing identity profile");
            }
            String value = claim.encode();
            UUID id = UUID.fromString(proxyId);
            String signature = keys == null ? IdentityClaim.sign(value, id) : keys.signJava(value, id);
            return attach(profile, ForwardingAttributes.IDENTITY, value, onFailure)
                    && attach(profile, ForwardingAttributes.IDENTITY_SIGNATURE, signature, onFailure);
        } catch (RuntimeException | LinkageError failure) {
            onFailure.accept(failure);
            return false;
        }
    }

    /**
     * Checks the offline forwarding carrier without creating a live player profile.
     *
     * @param handlerClass the loaded proxy connection implementation, or null if missing
     * @param onFailure receives the capability failure
     * @return whether the required members are accessible
     */
    static boolean probeOfflineCarrier(Class<?> handlerClass, Consumer<Throwable> onFailure) {
        try {
            if (handlerClass == null) {
                throw new ClassNotFoundException("Bungee login handler unavailable");
            }
            Field profile = loginProfileField(handlerClass);
            Class<?> type = profile.getType();
            java.lang.reflect.Method getter = handlerClass.getMethod("getLoginProfile");
            if (!type.isAssignableFrom(getter.getReturnType())) {
                throw new NoSuchMethodException("Unexpected login profile return type");
            }
            Field properties = type.getDeclaredField(PROPERTIES_FIELD);
            properties.setAccessible(true);
            Class<?> array = properties.getType();
            Class<?> property = array.getComponentType();
            type.getConstructor(String.class, String.class, array);
            property.getConstructor(String.class, String.class);
            property.getMethod(NAME_GETTER);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            onFailure.accept(failure);
            return false;
        }
    }

    /**
     * Creates the offline carrier without changing authentication or connection UUID.
     *
     * @param connection the login connection
     * @param name the forwarded name
     * @param uuid the forwarded connection UUID
     * @param onFailure receives the injection failure
     * @return whether a profile is available
     */
    static boolean ensureOfflineProfile(Object connection, String name, UUID uuid, Consumer<Throwable> onFailure) {
        try {
            Field profile = loginProfileField(connection.getClass());
            if (profile.get(connection) == null) {
                Class<?> type = profile.getType();
                Class<?> array = type.getDeclaredField(PROPERTIES_FIELD).getType();
                Object empty = Array.newInstance(array.getComponentType(), 0);
                profile.set(connection, type.getConstructor(String.class, String.class, array)
                        .newInstance(uuid.toString().replace("-", ""), name, empty));
            }
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            onFailure.accept(failure);
            return false;
        }
    }

    private static Field loginProfileField(Class<?> owner) throws NoSuchFieldException {
        while (owner != null) {
            try {
                Field field = owner.getDeclaredField("loginProfile");
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException absent) {
                owner = owner.getSuperclass();
            }
        }
        throw new NoSuchFieldException("loginProfile");
    }

    /**
     * Replaces the profile's properties with an empty array of the type this proxy build uses.
     *
     * @param loginProfile the BungeeCord login profile; may be null
     * @param onFailure     receives the reason when the profile could not be updated
     * @return true when the profile was updated
     */
    static boolean clear(Object loginProfile, Consumer<Throwable> onFailure) {
        if (loginProfile == null) {
            return false;
        }

        try {
            Field field = propertiesField(loginProfile);
            field.set(loginProfile, Array.newInstance(field.getType().getComponentType(), 0));
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            onFailure.accept(failure);
            return false;
        }
    }

    /**
     * Adds a property to the profile, replacing a previous property of the same name.
     *
     * <p>Existing properties are preserved, and the same-named one is dropped rather than
     * duplicated, so a profile that already carries this attestation ends up with exactly one
     * copy whose value is the one passed here.</p>
     *
     * @param loginProfile the BungeeCord login profile; may be null
     * @param name         the property name
     * @param value        the property value
     * @param onFailure    receives the reason when the profile could not be updated
     * @return true when the profile was updated
     */
    static boolean attach(Object loginProfile, String name, String value,
                          Consumer<Throwable> onFailure) {
        if (loginProfile == null) {
            return false;
        }

        try {
            Field field = propertiesField(loginProfile);
            Class<?> propertyType = field.getType().getComponentType();
            Constructor<?> constructor = propertyType.getConstructor(String.class, String.class);

            Object existing = field.get(loginProfile);
            int length = existing == null ? 0 : Array.getLength(existing);

            // Two passes: the first one drops a previous copy of this attestation, so the
            // replacement array is allocated with exactly the number of entries that survive.
            int kept = 0;
            for (int i = 0; i < length; i++) {
                if (!name.equals(propertyName(Array.get(existing, i)))) {
                    kept++;
                }
            }

            Object updated = Array.newInstance(propertyType, kept + 1);
            int index = 0;
            for (int i = 0; i < length; i++) {
                Object property = Array.get(existing, i);
                if (name.equals(propertyName(property))) {
                    continue;
                }
                Array.set(updated, index++, property);
            }
            Array.set(updated, index, constructor.newInstance(name, value));

            field.set(loginProfile, updated);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            onFailure.accept(failure);
            return false;
        }
    }

    /**
     * Drops every property with the given name, keeping the rest in order.
     *
     * <p>Used to remove client-supplied copies of a reserved FastLoginPlus
     * property before the proxy attaches its own value.</p>
     *
     * @param loginProfile the BungeeCord login profile; may be null
     * @param name         the property name to drop
     * @param onFailure    receives the reason when the profile could not be updated
     * @return true when the profile no longer carries a property of that name
     */
    static boolean remove(Object loginProfile, String name, Consumer<Throwable> onFailure) {
        if (loginProfile == null) {
            return false;
        }

        try {
            Field field = propertiesField(loginProfile);
            Object existing = field.get(loginProfile);
            int length = existing == null ? 0 : Array.getLength(existing);

            int kept = 0;
            for (int i = 0; i < length; i++) {
                if (!name.equals(propertyName(Array.get(existing, i)))) {
                    kept++;
                }
            }
            if (kept == length) {
                return true;
            }

            Object updated = Array.newInstance(field.getType().getComponentType(), kept);
            int index = 0;
            for (int i = 0; i < length; i++) {
                Object property = Array.get(existing, i);
                if (!name.equals(propertyName(property))) {
                    Array.set(updated, index++, property);
                }
            }
            field.set(loginProfile, updated);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            onFailure.accept(failure);
            return false;
        }
    }

    /**
     * Returns the accessible {@code properties} field of the profile's class.
     *
     * @param loginProfile the BungeeCord login profile
     * @return the field, made accessible
     * @throws NoSuchFieldException when this proxy build does not expose that field
     */
    private static Field propertiesField(Object loginProfile) throws NoSuchFieldException {
        Field field = loginProfile.getClass().getDeclaredField(PROPERTIES_FIELD);
        field.setAccessible(true);
        return field;
    }

    /**
     * Reads the name of a property instance, whichever {@code Property} class it belongs to.
     *
     * @param property a property instance from the profile's array
     * @return the property name
     * @throws ReflectiveOperationException when the instance does not expose a name getter
     */
    private static String propertyName(Object property) throws ReflectiveOperationException {
        return (String) property.getClass().getMethod(NAME_GETTER).invoke(property);
    }
}
