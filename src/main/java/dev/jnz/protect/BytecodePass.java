package dev.jnz.protect;

import java.util.EnumSet;
import java.util.Set;
import java.util.StringJoiner;

/** GUI、配置文件、CLI 和两条 ASM 处理路径共用的开关。 */
public enum BytecodePass {
    NUMBERS("numbers", "数字常量混淆", "用随机异或和加减表达式重建 int、long 常量"),
    FLOATS("floats", "浮点常量混淆", "从混淆后的原始位模式重建 float 和 double"),
    ARITHMETIC("arithmetic", "算术混淆", "将整数加减替换为混合布尔算术表达式"),
    BITWISE("bitwise", "位运算混淆", "替换整数 AND、OR、XOR 运算"),
    INCREMENTS("increments", "自增自减混淆", "用随机偏移和读写序列替换 IINC"),
    COMPARISONS("comparisons", "条件比较混淆", "重新编码整数相等和大小比较"),
    SWITCHES("switches", "Switch 键混淆", "重新编码并重排分支键，保留默认分支"),
    LOCALS("locals", "局部变量槽位置换", "打乱单槽局部变量的位置，保留参数和双槽值"),
    METHODS("methods", "方法顺序打乱", "仅重排已选的普通方法，保留字段和初始化器顺序"),
    NAMES("names", "局部变量改名", "改写局部变量调试表中的名称，保留反射参数名"),
    DEBUG("debug", "调试信息清理", "去除选中方法的行号，整类选中时同时去除源文件信息");

    public final String key, title, hint;

    BytecodePass(String key, String title, String hint) {
        this.key = key;
        this.title = title;
        this.hint = hint;
    }

    public static EnumSet<BytecodePass> parse(String value) {
        if ("strong".equals(value)) return EnumSet.allOf(BytecodePass.class);
        EnumSet<BytecodePass> selected = EnumSet.noneOf(BytecodePass.class);
        if ("off".equals(value)) return selected;
        for (String item : value.split(",", -1)) {
            String name = item.trim();
            BytecodePass pass = null;
            for (BytecodePass candidate : values()) if (candidate.key.equals(name)) pass = candidate;
            if (pass == null) throw new IllegalArgumentException("未知字节码混淆项 " + name);
            if (!selected.add(pass)) throw new IllegalArgumentException("重复的字节码混淆项 " + name);
        }
        return selected;
    }

    public static String format(Set<BytecodePass> selected) {
        if (selected.isEmpty()) return "off";
        if (selected.size() == values().length) return "strong";
        StringJoiner names = new StringJoiner(",");
        for (BytecodePass pass : values()) if (selected.contains(pass)) names.add(pass.key);
        return names.toString();
    }
}
