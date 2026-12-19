/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package protocolsupport.api;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolSupportSignaturesTest {

    private static final String MANIFEST = "/protocolsupport-api-signatures.txt";

    @Test
    void shimMatchesPinnedSignatures() throws Exception {
        Map<String, SortedSet<String>> expected = loadManifest();
        for (Map.Entry<String, SortedSet<String>> entry : expected.entrySet()) {
            Class<?> type = Class.forName(entry.getKey());
            assertTrue(Modifier.isPublic(type.getModifiers()), entry.getKey() + " must be public");
            SortedSet<String> actual = new TreeSet<String>();
            for (Method method : type.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                assertTrue(Modifier.isPublic(method.getModifiers()),
                        entry.getKey() + "#" + method.getName() + " must be public");
                actual.add(descriptor(method));
            }
            assertEquals(entry.getValue(), actual, "Signature drift in " + entry.getKey());
        }
    }

    @Test
    void optionalRealArtifactProvidesPinnedSignatures() throws Exception {
        String path = System.getProperty("flp.protocolsupport.jar", "").trim();
        Assumptions.assumeTrue(!path.isEmpty(),
                "Pass -Pflp.protocolsupport.jar=<jar> to compare against a real ProtocolSupport API jar");
        File jar = new File(path);
        assertTrue(jar.isFile(), "Missing ProtocolSupport jar: " + path);
        Map<String, ClassInfo> classes = readClasses(jar);
        for (Map.Entry<String, SortedSet<String>> entry : loadManifest().entrySet()) {
            ClassInfo type = classes.get(entry.getKey());
            assertNotNull(type, "Real ProtocolSupport jar is missing " + entry.getKey());
            assertTrue(Modifier.isPublic(type.access), entry.getKey() + " must be public");
            for (String signature : entry.getValue()) {
                assertTrue(hasPublicMethod(classes, entry.getKey(), signature, new HashSet<String>()),
                        "Real ProtocolSupport jar does not provide " + entry.getKey() + "#" + signature);
            }
        }
    }

    private static Map<String, SortedSet<String>> loadManifest() throws IOException {
        InputStream stream = ProtocolSupportSignaturesTest.class.getResourceAsStream(MANIFEST);
        assertNotNull(stream, "Missing signature manifest " + MANIFEST);
        Map<String, SortedSet<String>> result = new LinkedHashMap<String, SortedSet<String>>();
        byte[] bytes = readAll(stream);
        stream.close();
        for (String rawLine : new String(bytes, StandardCharsets.UTF_8).split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int split = line.indexOf(' ');
            assertTrue(split > 0, "Invalid manifest line: " + line);
            String owner = line.substring(0, split);
            String signature = line.substring(split + 1).trim();
            SortedSet<String> methods = result.get(owner);
            if (methods == null) {
                methods = new TreeSet<String>();
                result.put(owner, methods);
            }
            assertTrue(methods.add(signature), "Duplicate manifest entry: " + line);
        }
        assertTrue(!result.isEmpty(), "Empty signature manifest");
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, ClassInfo> readClasses(File jar) throws IOException {
        Map<String, ClassInfo> classes = new HashMap<String, ClassInfo>();
        ZipFile zip = new ZipFile(jar);
        try {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                if (!name.endsWith(".class") || name.startsWith("META-INF/versions/") ||
                        name.equals("module-info.class") || name.endsWith("/module-info.class")) {
                    continue;
                }
                InputStream stream = zip.getInputStream(entry);
                byte[] bytes = readAll(stream);
                stream.close();
                ClassInfo info = parseClass(bytes);
                classes.put(info.name, info);
            }
        } finally {
            zip.close();
        }
        return classes;
    }

    private static boolean hasPublicMethod(Map<String, ClassInfo> classes, String owner, String signature,
                                           Set<String> visited) {
        ClassInfo info = classes.get(owner);
        if (info == null || !visited.add(owner)) {
            return false;
        }
        Integer access = info.methods.get(signature);
        if (access != null) {
            return Modifier.isPublic(access.intValue());
        }
        if (info.superName != null && hasPublicMethod(classes, info.superName, signature, visited)) {
            return true;
        }
        for (String iface : info.interfaces) {
            if (hasPublicMethod(classes, iface, signature, visited)) {
                return true;
            }
        }
        return false;
    }

    private static String descriptor(Method method) {
        StringBuilder builder = new StringBuilder(method.getName()).append('(');
        for (Class<?> parameter : method.getParameterTypes()) {
            builder.append(typeDescriptor(parameter));
        }
        return builder.append(')').append(typeDescriptor(method.getReturnType())).toString();
    }

    private static String typeDescriptor(Class<?> type) {
        if (type == void.class) {
            return "V";
        }
        if (type == boolean.class) {
            return "Z";
        }
        if (type == byte.class) {
            return "B";
        }
        if (type == char.class) {
            return "C";
        }
        if (type == short.class) {
            return "S";
        }
        if (type == int.class) {
            return "I";
        }
        if (type == long.class) {
            return "J";
        }
        if (type == float.class) {
            return "F";
        }
        if (type == double.class) {
            return "D";
        }
        return 'L' + type.getName().replace('.', '/') + ';';
    }

    private static byte[] readAll(InputStream stream) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static ClassInfo parseClass(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readInt() != 0xCAFEBABE) {
            throw new IOException("Invalid class magic");
        }
        in.readUnsignedShort();
        in.readUnsignedShort();
        int constantCount = in.readUnsignedShort();
        String[] utf8 = new String[constantCount];
        int[] classNameIndexes = new int[constantCount];
        for (int i = 1; i < constantCount; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1:
                    utf8[i] = in.readUTF();
                    break;
                case 3:
                case 4:
                    skip(in, 4);
                    break;
                case 5:
                case 6:
                    skip(in, 8);
                    i++;
                    break;
                case 7:
                    classNameIndexes[i] = in.readUnsignedShort();
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    skip(in, 2);
                    break;
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    skip(in, 4);
                    break;
                case 15:
                    skip(in, 3);
                    break;
                default:
                    throw new IOException("Unsupported constant pool tag " + tag);
            }
        }
        int access = in.readUnsignedShort();
        String name = resolveClass(utf8, classNameIndexes, in.readUnsignedShort());
        int superIndex = in.readUnsignedShort();
        String superName = superIndex == 0 ? null : resolveClass(utf8, classNameIndexes, superIndex);
        int interfaceCount = in.readUnsignedShort();
        List<String> interfaces = new ArrayList<String>();
        for (int i = 0; i < interfaceCount; i++) {
            interfaces.add(resolveClass(utf8, classNameIndexes, in.readUnsignedShort()));
        }
        int fieldCount = in.readUnsignedShort();
        for (int i = 0; i < fieldCount; i++) {
            skip(in, 6);
            skipAttributes(in);
        }
        int methodCount = in.readUnsignedShort();
        Map<String, Integer> methods = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < methodCount; i++) {
            int methodAccess = in.readUnsignedShort();
            String methodName = utf8[in.readUnsignedShort()];
            String methodDescriptor = utf8[in.readUnsignedShort()];
            skipAttributes(in);
            methods.put(methodName + methodDescriptor, Integer.valueOf(methodAccess));
        }
        skipAttributes(in);
        return new ClassInfo(name, superName, interfaces, methods, access);
    }

    private static String resolveClass(String[] utf8, int[] classNameIndexes, int constantIndex) throws IOException {
        if (constantIndex <= 0 || constantIndex >= classNameIndexes.length ||
                classNameIndexes[constantIndex] == 0) {
            throw new IOException("Constant pool entry is not a class: " + constantIndex);
        }
        return utf8[classNameIndexes[constantIndex]].replace('/', '.');
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        int count = in.readUnsignedShort();
        for (int i = 0; i < count; i++) {
            skip(in, 2);
            long length = in.readInt() & 0xffffffffL;
            skip(in, (int) length);
        }
    }

    private static void skip(DataInputStream in, int length) throws IOException {
        if (length < 0) {
            throw new IOException("Invalid class file length");
        }
        int remaining = length;
        while (remaining > 0) {
            int skipped = in.skipBytes(remaining);
            if (skipped <= 0) {
                throw new EOFException("Truncated class file");
            }
            remaining -= skipped;
        }
    }

    private static final class ClassInfo {

        final String name;
        final String superName;
        final List<String> interfaces;
        final Map<String, Integer> methods;
        final int access;

        ClassInfo(String name, String superName, List<String> interfaces, Map<String, Integer> methods, int access) {
            this.name = name;
            this.superName = superName;
            this.interfaces = interfaces;
            this.methods = methods;
            this.access = access;
        }
    }
}
