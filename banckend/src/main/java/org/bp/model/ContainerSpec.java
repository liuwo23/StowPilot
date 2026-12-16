package org.bp.model;

/**
 * 一种容器的规格，单位 cm。
 *
 * @param code   容器编码（CSV 主键）
 * @param length 长
 * @param width  宽
 * @param height 高
 */
public record ContainerSpec(String code, int length, int width, int height) {

    public ContainerSpec {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("容器编码不能为空");
        }
        if (length <= 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("容器 " + code + " 的尺寸必须为正数");
        }
    }

    /** 容积，单位 cm³。 */
    public long volume() {
        return (long) length * width * height;
    }
}
