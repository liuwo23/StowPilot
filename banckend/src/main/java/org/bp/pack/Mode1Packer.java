package org.bp.pack;

import com.github.skjolber.packing.api.Box;
import com.github.skjolber.packing.api.BoxItem;
import com.github.skjolber.packing.api.Container;
import com.github.skjolber.packing.api.ContainerItem;
import com.github.skjolber.packing.api.PackagerResult;
import com.github.skjolber.packing.api.Placement;
import com.github.skjolber.packing.api.Stack;
import com.github.skjolber.packing.packer.laff.LargestAreaFitFirstPackager;
import org.bp.io.InputData;
import org.bp.model.CargoSpec;
import org.bp.model.ContainerSpec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模式1：只允许使用 1 个容器，在候选型号中挑选最合适的那个。
 *
 * <p>每个型号先尝试装下全部货物；装不下时再尝试两种移出方案：</p>
 * <ul>
 *   <li>{@link RemovalStrategy#LARGEST_FIRST}：按单件体积从大到小，依次移出 1、2、… 件；</li>
 *   <li>{@link RemovalStrategy#SMALLEST_FIRST}：按单件体积从小到大，依次移出 1、2、… 件。</li>
 * </ul>
 * <p>每种方案第一次能装下剩余货物即停止；同一型号内取利用率更高的方案（相同则取件数更多者）。</p>
 *
 * <p>跨型号评优：<b>装入件数多者优先</b>，其次利用率高者，最后依次比较容器体积（小者优先）、
 * 堆高（低者优先）、CSV 中的先后顺序。</p>
 *
 * <p>算法使用 LAFF（Largest Area Fit First）：逐层填充，堆得较扁，
 * 同样利用率下比 Plain 更适合"能装进去"这一目标。</p>
 */
public final class Mode1Packer {

    private static final int MAX_LOAD_WEIGHT = Integer.MAX_VALUE;

    /** 跨型号评优：装入件数多者优先，其次利用率高者，再按容器体积小、堆高低。 */
    private static final Comparator<Attempt> SELECTION =
            Comparator.<Attempt>comparingInt(attempt -> attempt.placements().size())
                    .reversed()
                    .thenComparing(Comparator.<Attempt>comparingLong(
                            attempt -> Math.round(attempt.utilization() * 1_000_000L)).reversed())
                    .thenComparingLong(attempt -> attempt.container().volume())
                    .thenComparingInt(Attempt::stackHeight);

    /** 同一型号内两种移出方案的比较：利用率高者优先，其次件数多者。 */
    private static final Comparator<Attempt> PARTIAL_PREFERENCE =
            Comparator.<Attempt>comparingLong(attempt -> Math.round(attempt.utilization() * 1_000_000L))
                    .reversed()
                    .thenComparing(Comparator.<Attempt>comparingInt(
                            attempt -> attempt.placements().size()).reversed());

    private static final int[][] ORIENTATIONS = {
            {0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}
    };

    /**
     * 执行装填。
     *
     * @return 装填方案；所有型号连一件货物都放不下时 {@code container() == null}，
     *         但仍会带上每个型号的试装评估
     */
    public PackingPlan pack(InputData input) {
        List<CargoSpec> units = expand(input.cargo());
        List<ContainerEvaluation> evaluations = new ArrayList<>();
        List<Attempt> candidates = new ArrayList<>();

        try (LargestAreaFitFirstPackager packager = LargestAreaFitFirstPackager.newBuilder().build()) {
            for (ContainerSpec spec : input.containers()) {
                Attempt attempt = bestAttempt(packager, spec, units);
                evaluations.add(new ContainerEvaluation(
                        spec.code(),
                        spec.length(),
                        spec.width(),
                        spec.height(),
                        attempt != null && attempt.complete() && attempt.removed().isEmpty(),
                        attempt == null ? 0 : attempt.placements().size(),
                        input.totalPieces(),
                        attempt == null ? 0 : attempt.utilization(),
                        attempt == null ? 0 : attempt.stackHeight(),
                        spec.volume(),
                        attempt == null ? 0 : attempt.removed().size(),
                        attempt == null ? null : attempt.strategy()));
                if (attempt != null) {
                    candidates.add(attempt);
                }
            }
        }

        if (candidates.isEmpty()) {
            return new PackingPlan(false, null, 0, 0, 0,
                    input.totalPieces(), 0, 0,
                    List.of(), List.of(), null, evaluations);
        }

        Attempt best = candidates.stream().min(SELECTION).orElseThrow();
        return new PackingPlan(best.complete() && best.removed().isEmpty(), best.container(), best.utilization(),
                best.cargoVolume(), best.container().volume(),
                input.totalPieces(), best.placements().size(), best.stackHeight(),
                best.placements(), best.removed(), best.strategy(), evaluations);
    }

    /** 找出任何候选容器都装不下的货物编码（用于失败时给出可读原因）。 */
    public List<String> oversizedCargo(InputData input) {
        List<String> codes = new ArrayList<>();
        for (CargoSpec cargo : input.cargo()) {
            boolean fitsSomewhere = input.containers().stream()
                    .anyMatch(container -> fits(cargo, container));
            if (!fitsSomewhere) {
                codes.add(cargo.code());
            }
        }
        return codes;
    }

    /**
     * 单个型号的最优装法：全量装得下就直接用；否则两种移出方案各试一次，取利用率更高者。
     *
     * @return 装填方案；连一件都放不下时返回 {@code null}
     */
    private Attempt bestAttempt(LargestAreaFitFirstPackager packager, ContainerSpec spec, List<CargoSpec> units) {
        Attempt full = attempt(packager, spec, units, List.of(), null);
        if (full.complete()) {
            return full;
        }

        List<Attempt> partials = new ArrayList<>(RemovalStrategy.values().length);
        for (RemovalStrategy strategy : RemovalStrategy.values()) {
            Attempt partial = removalAttempt(packager, spec, units, strategy);
            if (partial != null) {
                partials.add(partial);
            }
        }
        return partials.stream().min(PARTIAL_PREFERENCE).orElse(null);
    }

    /**
     * 按给定顺序依次移出 1、2、… 件，第一次能装下剩余货物即返回。
     *
     * @return 该移出方案的结果；移空仍装不下时返回 {@code null}
     */
    private Attempt removalAttempt(LargestAreaFitFirstPackager packager, ContainerSpec spec,
                                   List<CargoSpec> units, RemovalStrategy strategy) {
        List<CargoSpec> ordered = new ArrayList<>(units);
        Comparator<CargoSpec> byVolume = Comparator.comparingLong(CargoSpec::unitVolume);
        ordered.sort(strategy == RemovalStrategy.LARGEST_FIRST ? byVolume.reversed() : byVolume);

        long[] removedVolume = new long[ordered.size() + 1];
        for (int i = 0; i < ordered.size(); i++) {
            removedVolume[i + 1] = removedVolume[i] + ordered.get(i).unitVolume();
        }
        long totalVolume = removedVolume[ordered.size()];

        for (int remove = 1; remove < ordered.size(); remove++) {
            if (totalVolume - removedVolume[remove] > spec.volume()) {
                // 剩余货物总体积已超过容器容积，必然装不下，跳过试装
                continue;
            }
            List<RemovedCargo> removed = new ArrayList<>(remove);
            for (CargoSpec unit : ordered.subList(0, remove)) {
                removed.add(new RemovedCargo(unit.code(), unit.length(), unit.width(), unit.height()));
            }
            List<CargoSpec> remaining = new ArrayList<>(ordered.subList(remove, ordered.size()));
            Attempt attempt = attempt(packager, spec, remaining, removed, strategy);
            if (attempt.complete()) {
                return attempt;
            }
        }
        return null;
    }

    private Attempt attempt(LargestAreaFitFirstPackager packager, ContainerSpec spec,
                            List<CargoSpec> units, List<RemovedCargo> removed, RemovalStrategy strategy) {
        Container container = Container.newBuilder()
                .withId(spec.code())
                .withSize(spec.length(), spec.width(), spec.height())
                .withEmptyWeight(0)
                .withMaxLoadWeight(MAX_LOAD_WEIGHT)
                .build();

        List<ContainerItem> containerItems = ContainerItem.newListBuilder()
                .withContainer(container, 1)
                .build();

        PackagerResult result = packager.newResultBuilder()
                .withContainerItems(containerItems)
                .withBoxItems(boxItems(units))
                .withMaxContainerCount(1)
                .withInsertionOrder(true)
                .build();

        List<PlacedBox> placements = new ArrayList<>();
        int stackHeight = 0;
        long cargoVolume = 0;
        double utilization = 0;

        if (result.size() > 0) {
            Stack stack = result.get(0).getStack();
            stackHeight = stack.getDz();
            cargoVolume = stack.getVolume();
            utilization = (double) cargoVolume / container.getVolume();
            for (Placement placement : stack.getPlacements()) {
                placements.add(new PlacedBox(
                        placement.getBoxItem().getBox().getId(),
                        placement.getAbsoluteX(),
                        placement.getAbsoluteY(),
                        placement.getAbsoluteZ(),
                        placement.getStackValue().getDx(),
                        placement.getStackValue().getDy(),
                        placement.getStackValue().getDz()));
            }
        }

        boolean complete = result.isSuccess() && placements.size() == units.size();
        return new Attempt(spec, placements, removed, strategy, complete, utilization, cargoVolume, stackHeight);
    }

    /** 把"每种货物若干件"展开成"每件一条"，便于按件移出。 */
    private static List<CargoSpec> expand(List<CargoSpec> cargo) {
        List<CargoSpec> units = new ArrayList<>();
        for (CargoSpec spec : cargo) {
            for (int i = 0; i < spec.count(); i++) {
                units.add(new CargoSpec(spec.code(), spec.length(), spec.width(), spec.height(), 1));
            }
        }
        return units;
    }

    private static List<BoxItem> boxItems(List<CargoSpec> units) {
        Map<String, CargoSpec> firstByCode = new LinkedHashMap<>();
        Map<String, Integer> countByCode = new LinkedHashMap<>();
        for (CargoSpec unit : units) {
            firstByCode.putIfAbsent(unit.code(), unit);
            countByCode.merge(unit.code(), 1, Integer::sum);
        }

        List<BoxItem> items = new ArrayList<>(firstByCode.size());
        for (Map.Entry<String, CargoSpec> entry : firstByCode.entrySet()) {
            CargoSpec unit = entry.getValue();
            Box box = Box.newBuilder()
                    .withId(unit.code())
                    .withSize(unit.length(), unit.width(), unit.height())
                    .withRotate3D()
                    .withWeight(0)
                    .build();
            items.add(new BoxItem(box, countByCode.get(entry.getKey())));
        }
        return items;
    }

    /** 货物在允许 3D 旋转时能否放进某个容器。 */
    private static boolean fits(CargoSpec cargo, ContainerSpec container) {
        int[] box = {cargo.length(), cargo.width(), cargo.height()};
        int[] bin = {container.length(), container.width(), container.height()};
        for (int[] orientation : ORIENTATIONS) {
            if (box[orientation[0]] <= bin[0]
                    && box[orientation[1]] <= bin[1]
                    && box[orientation[2]] <= bin[2]) {
                return true;
            }
        }
        return false;
    }

    private record Attempt(
            ContainerSpec container,
            List<PlacedBox> placements,
            List<RemovedCargo> removed,
            RemovalStrategy strategy,
            boolean complete,
            double utilization,
            long cargoVolume,
            int stackHeight) {

        private Attempt {
            placements = List.copyOf(placements);
            removed = List.copyOf(removed);
        }
    }
}
