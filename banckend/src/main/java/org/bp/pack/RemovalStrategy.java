package org.bp.pack;

/** 装不下时的移出顺序。 */
public enum RemovalStrategy {

    /** 方案一：按单件体积从大到小依次移出。 */
    LARGEST_FIRST("大件优先"),

    /** 方案二：按单件体积从小到大依次移出。 */
    SMALLEST_FIRST("小件优先");

    private final String label;

    RemovalStrategy(String label) {
        this.label = label;
    }

    /** 面向控制台的中文名称。 */
    public String label() {
        return label;
    }
}
