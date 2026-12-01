package com.gymvip.architecture;

import org.junit.jupiter.api.Test;
import org.springframework.asm.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Bytecode checks also inspect method calls, FQCNs and constructor dependencies. */
class LayeredArchitectureTest {
    private static final Path CLASSES = Path.of("target/classes/com/gymvip");
    private record Node(String name, Set<String> annotations, Set<String> dependencies) {}

    private static List<Node> classes() throws IOException {
        List<Node> result = new ArrayList<>();
        try (var paths = Files.walk(CLASSES)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".class")).toList()) {
                Set<String> annotations = new TreeSet<>(), dependencies = new TreeSet<>();
                var reader = new ClassReader(Files.readAllBytes(path));
                reader.accept(new ClassVisitor(Opcodes.ASM9) {
                    private void descriptor(String value) {
                        if (value == null) return;
                        var matcher = java.util.regex.Pattern.compile("L([^;<]+)").matcher(value);
                        while (matcher.find()) dependencies.add(matcher.group(1).replace('/', '.'));
                    }
                    @Override public AnnotationVisitor visitAnnotation(String value, boolean visible) {
                        annotations.add(Type.getType(value).getClassName());
                        return null;
                    }
                    @Override public void visit(int version, int access, String name, String signature, String parent, String[] interfaces) {
                        descriptor(signature);
                        if (parent != null) dependencies.add(parent.replace('/', '.'));
                        if (interfaces != null) for (String it : interfaces) dependencies.add(it.replace('/', '.'));
                    }
                    @Override public FieldVisitor visitField(int access, String name, String type, String signature, Object value) {
                        descriptor(type); descriptor(signature); return null;
                    }
                    @Override public MethodVisitor visitMethod(int access, String name, String type, String signature, String[] exceptions) {
                        descriptor(type); descriptor(signature);
                        return new MethodVisitor(Opcodes.ASM9) {
                            @Override public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean itf) {
                                dependencies.add(owner.replace('/', '.')); descriptor(desc);
                            }
                            @Override public void visitFieldInsn(int opcode, String owner, String field, String desc) {
                                dependencies.add(owner.replace('/', '.')); descriptor(desc);
                            }
                            @Override public void visitTypeInsn(int opcode, String type) { dependencies.add(type.replace('/', '.')); }
                            @Override public void visitLdcInsn(Object value) {
                                if (value instanceof Type type) descriptor(type.getDescriptor());
                            }
                        };
                    }
                }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                result.add(new Node(reader.getClassName().replace('/', '.'), annotations, dependencies));
            }
        }
        assertFalse(result.isEmpty(), "No production bytecode inspected");
        return result;
    }

    @Test void restControllersAreCentralizedWithoutParallelRoots() throws Exception {
        var nodes = classes();
        var controllers = nodes.stream().filter(n -> n.annotations.contains("org.springframework.web.bind.annotation.RestController")).toList();
        assertFalse(controllers.isEmpty());
        assertEquals(List.of(), controllers.stream().map(Node::name)
                .filter(name -> !name.substring(0, name.lastIndexOf('.')).equals("com.gymvip.controller")).toList());
        assertEquals(List.of(), nodes.stream().map(Node::name).filter(name -> name.matches("com\\.gymvip\\.(features|catalog|enterprise|saas|training|shared)\\..*")).toList());
    }

    @Test void servicesAreCentralizedOrExplicitSecurityAndAdapterComponents() throws Exception {
        assertEquals(List.of(), classes().stream().filter(n -> n.annotations.contains("org.springframework.stereotype.Service"))
                .map(Node::name).filter(name -> !name.matches("com\\.gymvip\\.(service|security|integration|scheduler)\\.[^.]+"))
                .toList());
    }

    @Test void repositoriesAndEntitiesNeverCallWebControllers() throws Exception {
        var violations = new TreeSet<String>();
        for (Node node : classes()) {
            if (!node.name.startsWith("com.gymvip.repository.") && !node.name.startsWith("com.gymvip.entity.")) continue;
            for (String dependency : node.dependencies)
                if (dependency.startsWith("com.gymvip.controller.") || dependency.startsWith("org.springframework.web."))
                    violations.add(node.name + " -> " + dependency);
        }
        assertEquals(Set.of(), violations);
    }

    @Test void controllerPersistenceDebtCannotGrowSilently() throws Exception {
        var violations = new TreeSet<String>();
        for (Node node : classes()) {
            if (!node.annotations.contains("org.springframework.web.bind.annotation.RestController")) continue;
            for (String dependency : node.dependencies)
                if (dependency.startsWith("com.gymvip.repository.") || dependency.equals("org.springframework.jdbc.core.JdbcTemplate"))
                    violations.add(node.name + " -> " + dependency);
        }
        var known = new TreeSet<>(Files.readAllLines(Path.of("src/test/resources/architecture-controller-persistence-debt.txt")));
        known.removeIf(line -> line.isBlank() || line.startsWith("#"));
        assertEquals(known, violations, "Remove debt from the inventory after extracting a verified use case; never add exceptions without review.");
    }

    @Test void membershipControllerHasNoDirectPersistenceDependency() throws Exception {
        Node controller = classes().stream().filter(n -> n.name.equals("com.gymvip.controller.MembershipController"))
                .findFirst().orElseThrow();
        var persistence = new TreeSet<String>();
        for (String dependency : controller.dependencies)
            if (dependency.startsWith("com.gymvip.repository.") || dependency.equals("org.springframework.jdbc.core.JdbcTemplate"))
                persistence.add(dependency);
        assertEquals(Set.of(), persistence, "Membership HTTP entry points must delegate scope decisions to a service.");
    }
}
