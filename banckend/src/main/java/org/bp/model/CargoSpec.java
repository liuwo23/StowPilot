package org.bp.model;

/**
 * 一种货物的规格，单位 cm。
 *
 * @param code   货物编码（CSV 主键）
 * @param length 长
 * @param width  宽
 * @param height 高
 * @param count  数量
 */
public record CargoSpec(String code, int length, int width, int height, int count) {

    public CargoSpec {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("货物编码不能为空");
        }
        if (length <= 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("货物 " + code + " 的尺寸必须为正数");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("货物 " + code + " 的数量必须为正整数");
        }
    }

    /** 单件体积，单位 cm³。 */
    public long unitVolume() {
        return (long) length * width * height;
    }

    /** 该种货物总体积，单位 cm³。 */
    public long volume() {
        return unitVolume() * count;
    }
}
