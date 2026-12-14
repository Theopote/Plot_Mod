package com.plot.plugin.bridge;

import java.io.IOException;
import net.fabricmc.loader.impl.transformer.PackageAccessFixer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/** Reproduce Fabric's mapped package access without bootstrapping Minecraft in the shared test loader. */
final class RegistryIsolationChecks extends ClassLoader {
    private RegistryIsolationChecks() { super(RegistryChecks.class.getClassLoader()); }

    @Override protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        boolean minecraft = name.startsWith("net.minecraft.");
        if (!minecraft && !name.startsWith("com.plot.")) return super.loadClass(name, resolve);
        Class<?> loaded = findLoadedClass(name);
        if (loaded == null) {
            try (var in = getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in == null) throw new ClassNotFoundException(name);
                byte[] bytes = in.readAllBytes();
                if (minecraft) {
                    var reader = new ClassReader(bytes);
                    var writer = new ClassWriter(reader, 0);
                    reader.accept(new PackageAccessFixer(Opcodes.ASM9, writer), 0);
                    bytes = writer.toByteArray();
                }
                loaded = defineClass(name, bytes, 0, bytes.length);
            } catch (IOException error) {
                throw new ClassNotFoundException(name, error);
            }
        }
        if (resolve) resolveClass(loaded);
        return loaded;
    }

    public static void main(String[] args) throws Exception {
        var loader = new RegistryIsolationChecks();
        loader.loadClass(RegistryChecks.class.getName()).getMethod("main", String[].class).invoke(null, (Object) args);
    }
}
