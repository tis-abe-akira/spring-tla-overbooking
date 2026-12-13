import tla2sany.drivers.SANY;
import tla2sany.modanalyzer.SpecObj;
import tla2sany.semantic.ExprOrOpArgNode;
import tla2sany.semantic.FormalParamNode;
import tla2sany.semantic.LetInNode;
import tla2sany.semantic.ModuleNode;
import tla2sany.semantic.NumeralNode;
import tla2sany.semantic.OpApplNode;
import tla2sany.semantic.OpDeclNode;
import tla2sany.semantic.OpDefNode;
import tla2sany.semantic.SemanticNode;
import tla2sany.semantic.StringNode;
import tla2sany.semantic.SymbolNode;
import util.SimpleFilenameToStream;

import java.io.ByteArrayOutputStream;
import java.io.FileReader;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Rule-based translator from pure TLA+ operators to Java.
 *
 * <p>Usage: {@code java -cp tla2tools.jar tools/tla2java/Tla2Java.java <mapping.properties> [--check]}
 *
 * <p>Every construct is translated by a fixed rule below; anything without a rule is rejected.
 */
public class Tla2Java {

    sealed interface Ty permits IntT, BoolT, EnumT, ElemT, SeqT, SetT, ProjT, AnyT {}

    record IntT() implements Ty {}

    record BoolT() implements Ty {}

    record EnumT(String name, String javaType, Set<String> values) implements Ty {}

    record ElemT(String name, String javaType) implements Ty {}

    record SeqT(Ty elem) implements Ty {}

    record SetT(Ty elem) implements Ty {}

    /** A TLA+ function that is erased in Java: f[x] becomes template.formatted(x). */
    record ProjT(Ty domain, Ty range, String template) implements Ty {}

    /** Element type of an empty set literal; unifies with any element type. */
    record AnyT() implements Ty {}

    record Expr(String code, Ty ty) {}

    record Method(String javaName, List<String> constants, Ty returnType) {}

    static final class TranslationError extends RuntimeException {
        TranslationError(SemanticNode at, String message) {
            super((at == null ? "" : at.getLocation() + ": ") + message);
        }
    }

    private final Properties map;
    private final ModuleNode module;
    private final Map<String, Ty> namedTypes = new HashMap<>();
    private final Map<String, Method> methodsBySignature = new HashMap<>();
    private final Map<String, String> methodSources = new LinkedHashMap<>();
    private final Set<String> helpers = new TreeSet<>();
    private final Set<String> usedConstants = new TreeSet<>();

    Tla2Java(Properties map, ModuleNode module) {
        this.map = map;
        this.module = module;
        for (String key : map.stringPropertyNames()) {
            if (key.startsWith("type.")) {
                String name = key.substring(5);
                namedTypes.put(name, new ElemT(name, map.getProperty(key)));
            } else if (key.startsWith("enum.")) {
                String name = key.substring(5);
                String[] parts = map.getProperty(key).split(":");
                namedTypes.put(name, new EnumT(name, parts[0], Set.of(parts[1].split(","))));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path mappingPath = Path.of(args[0]);
        boolean check = args.length > 1 && args[1].equals("--check");
        Properties map = new Properties();
        try (var reader = new FileReader(mappingPath.toFile(), java.nio.charset.StandardCharsets.UTF_8)) {
            map.load(reader);
        }
        Path root = Path.of("").toAbsolutePath();
        ModuleNode module = parse(root.resolve(map.getProperty("module")));
        String source = new Tla2Java(map, module).generate();
        Path output = root.resolve(map.getProperty("output"));
        if (check) {
            String current = Files.exists(output) ? Files.readString(output) : "";
            if (!current.equals(source)) {
                System.err.println("STALE: " + output + " differs from what " + mappingPath + " generates");
                System.exit(1);
            }
            System.out.println("OK: " + output + " is up to date");
            return;
        }
        Files.createDirectories(output.getParent());
        Files.writeString(output, source);
        System.out.println("Wrote " + output);
    }

    static ModuleNode parse(Path tla) throws Exception {
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        SpecObj spec = new SpecObj(tla.toString(), new SimpleFilenameToStream(tla.getParent().toString()));
        @SuppressWarnings("deprecation")
        int code = SANY.frontEndMain(spec, tla.toString(), new PrintStream(log, true, "UTF-8"));
        if (code != 0 || spec.getErrorLevel() > 2) {
            System.err.print(log);
            throw new IllegalStateException("SANY failed on " + tla);
        }
        return spec.getExternalModuleTable().getRootModule();
    }

    String generate() {
        for (String entry : map.getProperty("entries").split(",")) {
            OpDefNode def = findModuleOperator(entry, null);
            List<Ty> types = new ArrayList<>();
            for (FormalParamNode p : def.getParams()) {
                types.add(paramType(entry, p.getName().toString()));
            }
            method(def, types);
        }
        StringBuilder out = new StringBuilder();
        out.append("// Generated by tools/tla2java from ").append(map.getProperty("module"))
                .append(". Do not edit: change the spec or the mapping and regenerate.\n");
        out.append("package ").append(map.getProperty("package")).append(";\n\n");
        Set<String> imports = Arrays.stream(map.getProperty("imports", "").split(","))
                .map(String::strip)
                .filter(i -> !i.isEmpty())
                .collect(Collectors.toCollection(TreeSet::new));
        if (methodSources.values().stream().anyMatch(s -> s.contains("Set<"))) {
            imports.add("java.util.Set");
        }
        imports.add("java.util.List");
        if (!helpers.isEmpty()) {
            imports.add("java.util.LinkedHashSet");
            imports.add("java.util.function.IntPredicate");
        }
        if (methodSources.values().stream().anyMatch(s -> s.contains("Collectors."))) {
            imports.add("java.util.stream.Collectors");
        }
        for (String i : imports) {
            out.append("import ").append(i).append(";\n");
        }
        out.append("\npublic final class ").append(map.getProperty("class")).append(" {\n\n");
        out.append("    private ").append(map.getProperty("class")).append("() {}\n");
        for (String src : methodSources.values()) {
            out.append("\n").append(src);
        }
        for (String helper : helpers) {
            out.append("\n").append(HELPERS.get(helper));
        }
        out.append("}\n");
        return out.toString();
    }

    private static final Map<String, String> HELPERS = Map.of(
            "range",
            """
                private static Set<Integer> range(int from, int to) {
                    Set<Integer> result = new LinkedHashSet<>();
                    for (int i = from; i <= to; i++) {
                        result.add(i);
                    }
                    return result;
                }
            """,
            "chooseUnique",
            """
                private static int chooseUnique(Set<Integer> candidates, IntPredicate predicate) {
                    List<Integer> matches =
                            candidates.stream().filter(predicate::test).toList();
                    if (matches.size() != 1) {
                        throw new IllegalStateException("CHOOSE must have exactly one witness, found " + matches);
                    }
                    return matches.get(0);
                }
            """);

    private Ty paramType(String op, String param) {
        String prefix = "param." + op + "." + param;
        String type = map.getProperty(prefix + ".type");
        if (type == null) {
            throw new TranslationError(null, "no type mapping for " + prefix);
        }
        return parseType(type, map.getProperty(prefix + ".java"));
    }

    private Ty parseType(String text, String template) {
        text = text.strip();
        if (text.equals("Int")) {
            return new IntT();
        }
        if (text.equals("Bool")) {
            return new BoolT();
        }
        if (text.startsWith("Seq(")) {
            return new SeqT(parseType(text.substring(4, text.length() - 1), null));
        }
        if (text.startsWith("Set(")) {
            return new SetT(parseType(text.substring(4, text.length() - 1), null));
        }
        if (text.startsWith("Fcn(")) {
            String[] parts = text.substring(4, text.length() - 1).split(",");
            if (template == null) {
                throw new TranslationError(null, "Fcn type needs a java template: " + text);
            }
            return new ProjT(parseType(parts[0], null), parseType(parts[1], null), template);
        }
        Ty named = namedTypes.get(text);
        if (named == null) {
            throw new TranslationError(null, "unknown type " + text);
        }
        return named;
    }

    private OpDefNode findModuleOperator(String name, SemanticNode at) {
        for (OpDefNode d : module.getOpDefs()) {
            if (d.getName().toString().equals(name) && d.getOriginallyDefinedInModuleNode() == module) {
                return d;
            }
        }
        throw new TranslationError(at, "operator " + name + " is not defined in " + module.getName());
    }

    /** Monomorphizes a user operator for the given argument types and returns its Java method. */
    private Method method(OpDefNode def, List<Ty> argTypes) {
        String signature = def.getName().toString() + argTypes;
        Method existing = methodsBySignature.get(signature);
        if (existing != null) {
            return existing;
        }
        long sameName = methodsBySignature.keySet().stream()
                .filter(k -> k.startsWith(def.getName().toString() + "["))
                .count();
        String javaName = lowerFirst(def.getName().toString()) + (sameName == 0 ? "" : String.valueOf(sameName + 1));

        Map<String, Expr> env = new HashMap<>();
        List<String> javaParams = new ArrayList<>();
        FormalParamNode[] params = def.getParams();
        for (int i = 0; i < params.length; i++) {
            String name = params[i].getName().toString();
            Ty ty = argTypes.get(i);
            if (ty instanceof ProjT) {
                env.put(name, new Expr("", ty));
            } else {
                env.put(name, new Expr(name, ty));
                javaParams.add(javaType(ty, params[i]) + " " + name);
            }
        }
        Set<String> outerConstants = new TreeSet<>(usedConstants);
        usedConstants.clear();
        List<String> locals = new ArrayList<>();
        SemanticNode bodyNode = def.getBody();
        if (bodyNode instanceof LetInNode let) {
            for (OpDefNode d : let.getLets()) {
                if (d.getArity() != 0) {
                    throw new TranslationError(d, "LET operators with parameters have no rule");
                }
                Expr value = tr(d.getBody(), env);
                String local = d.getName().toString();
                locals.add("        " + javaType(value.ty(), d) + " " + local + " = " + value.code() + ";\n");
                env.put(local, new Expr(local, value.ty()));
            }
            bodyNode = let.getBody();
        }
        Expr body = tr(bodyNode, env);
        List<String> constants = new ArrayList<>(usedConstants);
        usedConstants.clear();
        usedConstants.addAll(outerConstants);
        usedConstants.addAll(constants);
        for (String c : constants) {
            Expr ce = constant(c, def);
            javaParams.add(javaType(ce.ty(), def) + " " + ce.code());
        }

        Method result = new Method(javaName, constants, body.ty());
        methodsBySignature.put(signature, result);
        String generic = needsTypeParameter(argTypes) || needsTypeParameter(List.of(body.ty())) ? "<T> " : "";
        methodSources.put(signature, "    public static " + generic + javaType(body.ty(), def) + " " + javaName + "("
                + String.join(", ", javaParams) + ") {\n" + String.join("", locals) + "        return " + body.code() + ";\n    }\n");
        return result;
    }

    private static boolean needsTypeParameter(List<Ty> types) {
        return types.stream().anyMatch(t -> switch (t) {
            case ElemT e -> e.javaType().contains("<T>");
            case SeqT s -> needsTypeParameter(List.of(s.elem()));
            case SetT s -> needsTypeParameter(List.of(s.elem()));
            case ProjT p -> needsTypeParameter(List.of(p.domain()));
            default -> false;
        });
    }

    private String javaType(Ty ty, SemanticNode at) {
        return switch (ty) {
            case IntT i -> "int";
            case BoolT b -> "boolean";
            case EnumT e -> e.javaType();
            case ElemT e -> e.javaType();
            case SeqT s -> "List<" + boxed(s.elem(), at) + ">";
            case SetT s -> "Set<" + boxed(s.elem(), at) + ">";
            case ProjT p -> throw new TranslationError(at, "an erased function has no Java type");
            case AnyT a -> throw new TranslationError(at, "cannot infer the element type of an empty set");
        };
    }

    private String boxed(Ty ty, SemanticNode at) {
        return switch (ty) {
            case IntT i -> "Integer";
            case BoolT b -> "Boolean";
            default -> javaType(ty, at);
        };
    }

    private Expr constant(String name, SemanticNode at) {
        String type = map.getProperty("const." + name + ".type");
        if (type == null) {
            throw new TranslationError(at, "no mapping for CONSTANT " + name);
        }
        Ty ty = parseType(type, map.getProperty("const." + name + ".java"));
        return ty instanceof ProjT ? new Expr("", ty) : new Expr(map.getProperty("const." + name + ".java"), ty);
    }

    private Expr tr(SemanticNode node, Map<String, Expr> env) {
        return switch (node) {
            case NumeralNode n -> new Expr(String.valueOf(n.val()), new IntT());
            case StringNode s -> throw new TranslationError(node, "string \"" + s.getRep()
                    + "\" is only allowed where it is compared with an enum");
            case LetInNode let -> translateLet(let, env);
            case OpApplNode appl -> translateAppl(appl, env);
            default -> throw new TranslationError(node, "no rule for " + node.getClass().getSimpleName());
        };
    }

    private Expr translateLet(LetInNode let, Map<String, Expr> env) {
        Map<String, Expr> inner = new HashMap<>(env);
        for (OpDefNode d : let.getLets()) {
            if (d.getArity() != 0) {
                throw new TranslationError(d, "LET operators with parameters have no rule");
            }
            Expr value = tr(d.getBody(), inner);
            inner.put(d.getName().toString(), new Expr("(" + value.code() + ")", value.ty()));
        }
        return tr(let.getBody(), inner);
    }

    private Expr translateAppl(OpApplNode appl, Map<String, Expr> env) {
        SymbolNode op = appl.getOperator();
        String name = op.getName().toString();
        ExprOrOpArgNode[] args = appl.getArgs();

        if (op instanceof FormalParamNode || (op instanceof OpDefNode && env.containsKey(name) && args.length == 0)) {
            Expr bound = env.get(name);
            if (bound == null) {
                throw new TranslationError(appl, "unbound symbol " + name);
            }
            return bound;
        }
        if (op instanceof OpDeclNode) {
            Expr c = constant(name, appl);
            if (!(c.ty() instanceof ProjT)) {
                usedConstants.add(name);
            }
            return c;
        }

        switch (name) {
            case "$FcnApply" -> {
                Expr f = tr(args[0], env);
                Expr x = tr(args[1], env);
                if (f.ty() instanceof SeqT s) {
                    expect(x, new IntT(), args[1]);
                    return new Expr(f.code() + ".get(" + x.code() + " - 1)", s.elem());
                }
                if (f.ty() instanceof ProjT p) {
                    expect(x, p.domain(), args[1]);
                    return new Expr(p.template().formatted(x.code()), p.range());
                }
                throw new TranslationError(appl, "function application on " + f.ty() + " has no rule");
            }
            case "Len" -> {
                Expr s = tr(args[0], env);
                if (!(s.ty() instanceof SeqT)) {
                    throw new TranslationError(appl, "Len expects a sequence, got " + s.ty());
                }
                return new Expr(s.code() + ".size()", new IntT());
            }
            case ".." -> {
                Expr lo = expect(tr(args[0], env), new IntT(), args[0]);
                Expr hi = expect(tr(args[1], env), new IntT(), args[1]);
                helpers.add("range");
                return new Expr("range(" + lo.code() + ", " + hi.code() + ")", new SetT(new IntT()));
            }
            case "$SetEnumerate" -> {
                if (args.length != 0) {
                    throw new TranslationError(appl, "only the empty set literal has a rule");
                }
                return new Expr("Set.of()", new SetT(new AnyT()));
            }
            case "=", "/=" -> {
                return equality(appl, name.equals("="), args, env);
            }
            case "<", "\\leq", ">", "\\geq" -> {
                Expr l = expect(tr(args[0], env), new IntT(), args[0]);
                Expr r = expect(tr(args[1], env), new IntT(), args[1]);
                String javaOp = switch (name) {
                    case "<" -> "<";
                    case "\\leq" -> "<=";
                    case ">" -> ">";
                    default -> ">=";
                };
                return new Expr(l.code() + " " + javaOp + " " + r.code(), new BoolT());
            }
            case "+", "-" -> {
                Expr l = expect(tr(args[0], env), new IntT(), args[0]);
                Expr r = expect(tr(args[1], env), new IntT(), args[1]);
                String fn = name.equals("+") ? "addExact" : "subtractExact";
                return new Expr("Math." + fn + "(" + l.code() + ", " + r.code() + ")", new IntT());
            }
            case "\\land", "\\lor" -> {
                String javaOp = name.equals("\\land") ? " && " : " || ";
                List<String> parts = new ArrayList<>();
                for (ExprOrOpArgNode a : args) {
                    parts.add("(" + expect(tr(a, env), new BoolT(), a).code() + ")");
                }
                return new Expr(String.join(javaOp, parts), new BoolT());
            }
            case "\\lnot" -> {
                return new Expr("!(" + expect(tr(args[0], env), new BoolT(), args[0]).code() + ")", new BoolT());
            }
            case "$IfThenElse" -> {
                Expr c = expect(tr(args[0], env), new BoolT(), args[0]);
                Expr t = tr(args[1], env);
                Expr e = tr(args[2], env);
                expect(e, t.ty(), args[2]);
                return new Expr("(" + c.code() + " ? " + t.code() + " : " + e.code() + ")", t.ty());
            }
            case "$SubsetOf", "$BoundedChoose", "$BoundedForall", "$BoundedExists" -> {
                return binder(appl, name, env);
            }
            default -> {
                if (op instanceof OpDefNode def && def.getOriginallyDefinedInModuleNode() == module) {
                    return call(appl, def, args, env);
                }
                throw new TranslationError(appl, "no rule for operator " + name);
            }
        }
    }

    private Expr equality(OpApplNode appl, boolean positive, ExprOrOpArgNode[] args, Map<String, Expr> env) {
        Expr l;
        Expr r;
        if (args[1] instanceof StringNode s) {
            l = tr(args[0], env);
            r = enumLiteral(l, s);
        } else if (args[0] instanceof StringNode s) {
            r = tr(args[1], env);
            l = enumLiteral(r, s);
        } else {
            l = tr(args[0], env);
            r = tr(args[1], env);
        }
        if (l.ty() instanceof SetT || r.ty() instanceof SetT) {
            if (!(l.ty() instanceof SetT && r.ty() instanceof SetT && unify(l.ty(), r.ty()))) {
                throw new TranslationError(appl, "cannot compare " + l.ty() + " with " + r.ty());
            }
            String code = r.code().equals("Set.of()")
                    ? l.code() + ".isEmpty()"
                    : l.code().equals("Set.of()") ? r.code() + ".isEmpty()" : l.code() + ".equals(" + r.code() + ")";
            return new Expr(positive ? code : "!(" + code + ")", new BoolT());
        }
        expect(r, l.ty(), args[1]);
        return new Expr(l.code() + (positive ? " == " : " != ") + r.code(), new BoolT());
    }

    private Expr enumLiteral(Expr other, StringNode s) {
        if (!(other.ty() instanceof EnumT e)) {
            throw new TranslationError(s, "string \"" + s.getRep() + "\" compared with non-enum " + other.ty());
        }
        String value = s.getRep().toString();
        if (!e.values().contains(value)) {
            throw new TranslationError(s, "\"" + value + "\" is not a value of " + e.name() + " " + e.values());
        }
        return new Expr(e.javaType() + "." + value, e);
    }

    private Expr binder(OpApplNode appl, String name, Map<String, Expr> env) {
        FormalParamNode[][] symbols = appl.getBdedQuantSymbolLists();
        if (symbols.length != 1 || symbols[0].length != 1) {
            throw new TranslationError(appl, name + " with more than one bound variable has no rule");
        }
        String var = symbols[0][0].getName().toString();
        Expr domain = tr(appl.getBdedQuantBounds()[0], env);
        if (!(domain.ty() instanceof SetT set) || !(set.elem() instanceof IntT)) {
            throw new TranslationError(appl, name + " over " + domain.ty() + " has no rule (only sets of Int)");
        }
        Map<String, Expr> inner = new HashMap<>(env);
        inner.put(var, new Expr(var, new IntT()));
        Expr predicate = expect(tr(appl.getArgs()[0], inner), new BoolT(), appl.getArgs()[0]);
        String lambda = var + " -> " + predicate.code();
        return switch (name) {
            case "$SubsetOf" -> new Expr(
                    domain.code() + ".stream().filter(" + lambda + ").collect(Collectors.toUnmodifiableSet())",
                    new SetT(new IntT()));
            case "$BoundedChoose" -> {
                helpers.add("chooseUnique");
                yield new Expr("chooseUnique(" + domain.code() + ", " + lambda + ")", new IntT());
            }
            case "$BoundedForall" -> new Expr(domain.code() + ".stream().allMatch(" + lambda + ")", new BoolT());
            default -> new Expr(domain.code() + ".stream().anyMatch(" + lambda + ")", new BoolT());
        };
    }

    private Expr call(OpApplNode appl, OpDefNode def, ExprOrOpArgNode[] args, Map<String, Expr> env) {
        List<Ty> types = new ArrayList<>();
        List<String> javaArgs = new ArrayList<>();
        for (ExprOrOpArgNode a : args) {
            Expr e = tr(a, env);
            types.add(e.ty());
            if (!(e.ty() instanceof ProjT)) {
                javaArgs.add(e.code());
            }
        }
        Method m = method(def, types);
        for (String c : m.constants()) {
            usedConstants.add(c);
            javaArgs.add(constant(c, appl).code());
        }
        return new Expr(m.javaName() + "(" + String.join(", ", javaArgs) + ")", m.returnType());
    }

    private Expr expect(Expr e, Ty want, SemanticNode at) {
        if (!unify(e.ty(), want)) {
            throw new TranslationError(at, "expected " + want + " but got " + e.ty());
        }
        return e;
    }

    private static boolean unify(Ty a, Ty b) {
        if (a instanceof AnyT || b instanceof AnyT) {
            return true;
        }
        if (a instanceof SetT x && b instanceof SetT y) {
            return unify(x.elem(), y.elem());
        }
        if (a instanceof SeqT x && b instanceof SeqT y) {
            return unify(x.elem(), y.elem());
        }
        return a.equals(b);
    }

    private static String lowerFirst(String s) {
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }
}
