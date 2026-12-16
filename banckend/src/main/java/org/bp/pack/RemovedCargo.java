package org.bp.pack;

/**
 * 因装不下而被移出的一件货物，单位 cm。
 *
 * <p>移出时保留货物在 CSV 中登记的原始姿态，便于人工核对。</p>
 */
public record RemovedCargo(String cargoCode, int length, int width, int height) {

    public RemovedCargo {
        if (cargoCode == null || cargoCode.isBlank()) {
            throw new IllegalArgumentException("被移出货物的编码不能为空");
        }
        if (length <= 0 || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("被移出货物 " + cargoCode + " 的尺寸必须为正数");
        }
    }

    /** 单件体积，单位 cm³。 */
    public long volume() {
        return (long) length * width * height;
    }
}
