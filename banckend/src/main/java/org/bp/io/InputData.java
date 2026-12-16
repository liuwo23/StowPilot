package org.bp.io;

import org.bp.model.CargoSpec;
import org.bp.model.ContainerSpec;

import java.util.List;

/** 一次装填的输入：候选容器型号 + 待装货物。 */
public record InputData(List<ContainerSpec> containers, List<CargoSpec> cargo) {

    public InputData {
        if (containers == null || containers.isEmpty()) {
            throw new IllegalArgumentException("没有可用的容器");
        }
        if (cargo == null || cargo.isEmpty()) {
            throw new IllegalArgumentException("没有待装货物");
        }
        containers = List.copyOf(containers);
        cargo = List.copyOf(cargo);
    }

    /** 货物总件数。 */
    public int totalPieces() {
        return cargo.stream().mapToInt(CargoSpec::count).sum();
    }

    /** 货物总体积，单位 cm³。 */
    public long cargoVolume() {
        return cargo.stream().mapToLong(CargoSpec::volume).sum();
    }
}
