package org.bp.pack;

/**
 * 一件已装填货物的最终姿态与绝对坐标，单位 cm。
 *
 * <p>坐标原点为容器的一角，{@code length/width/height} 是该件货物旋转后的实际边长。</p>
 */
public record PlacedBox(String cargoCode, int x, int y, int z, int length, int width, int height) {

    public int endX() {
        return x + length;
    }

    public int endY() {
        return y + width;
    }

    public int endZ() {
        return z + height;
    }

    public long volume() {
        return (long) length * width * height;
    }
}
