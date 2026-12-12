package dev.jnz.frontend.transform;

import java.util.*;

/** 顺序也是执行依赖顺序。配置只选择集合，先重建控制流再改写常量。 */
public enum Transform {
    FlowIRRoundTrip("基本块重建", new FlowIRRoundTrip()),
    SSARoundTrip("SSA变量重建", new SSARoundTrip()),
    ControlflowFlatteningSSA("SSA状态分派", new ControlflowFlatteningSSA()),
    ControlflowFlattening("控制流平坦化", new ControlflowFlattening()),
    ControlflowJump("不透明条件跳转", new ControlflowJump()),
    ArithmeticSubstitute("算术替换", new ArithmeticSubstitute()),
    NumberBasicEncrypt("数字常量编码", new NumberBasicEncrypt()),
    StringArrayedEncrypt("加密字符串数组", new StringArrayedEncrypt()),
    RuntimeMaterial("运行时状态扰动", new RuntimeMaterial()),
    AntiLLM("分析干扰标记", new AntiLLM());

    public final String title;
    final Stage stage;

    Transform(String title, Stage stage) {
        this.title = title;
        this.stage = stage;
    }

    public static EnumSet<Transform> parse(String value) {
        if ("all".equals(value)) return EnumSet.allOf(Transform.class);
        EnumSet<Transform> result = EnumSet.noneOf(Transform.class);
        if ("off".equals(value)) return result;
        for (String token : value.split(",", -1)) {
            Transform pass;
            try { pass = valueOf(token.trim()); }
            catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("未知扩展混淆项 " + token);
            }
            if (!result.add(pass)) throw new IllegalArgumentException("重复的扩展混淆项 " + token);
        }
        return result;
    }

    public static String format(Set<Transform> selected) {
        if (selected.isEmpty()) return "off";
        if (selected.size() == values().length) return "all";
        StringJoiner result = new StringJoiner(",");
        for (Transform pass : values()) if (selected.contains(pass)) result.add(pass.name());
        return result.toString();
    }
}
