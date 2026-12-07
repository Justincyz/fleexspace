package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.ZoneMatchType;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 分区匹配（规格 §7.4）：行级三方式（区间 / 前缀 / 清单，补丁 P0005）+ **最具体优先**。
 *
 * <p>领星原行为按行序首命中、无邮编范围行作全国通配，会把具体邮编吞掉误计低价（批次 O 缺陷）；
 * 复刻口径：① 无范围行（区间行 zipFrom/zipTo 为空）不参与匹配（保存时另行报警）；
 * ② 命中优先级（P0005）：**清单精确命中 > 前缀命中（前缀长者优先）> 区间命中（范围窄者优先）> 无邮编范围行**；
 * ③ 同方式同具体度时取行序最小者。
 * 哨兵段 00000-00000 是普通区间行：只命中字面邮编 00000（TC-WP08-007/008），不受优先级口径影响。
 */
public final class ZoneMatcher {

    /** 分区行的统一视图（分区方案行与物流费快照行共用）。 */
    public record RowView(String zoneCode, ZoneMatchType matchType, String zipFrom, String zipTo,
                          List<String> listValues, int sortOrder) {

        public RowView {
            matchType = matchType == null ? ZoneMatchType.RANGE : matchType;
            listValues = listValues == null ? List.of() : List.copyOf(listValues);
        }

        /** 现行区间行构造（兼容 WP-08 调用点）。 */
        public RowView(String zoneCode, String zipFrom, String zipTo, int sortOrder) {
            this(zoneCode, ZoneMatchType.RANGE, zipFrom, zipTo, List.of(), sortOrder);
        }

        public static RowView range(String zoneCode, String zipFrom, String zipTo, int sortOrder) {
            return new RowView(zoneCode, ZoneMatchType.RANGE, zipFrom, zipTo, List.of(), sortOrder);
        }

        public static RowView prefix(String zoneCode, String prefix, int sortOrder) {
            return new RowView(zoneCode, ZoneMatchType.PREFIX, prefix, null, List.of(), sortOrder);
        }

        public static RowView list(String zoneCode, List<String> values, int sortOrder) {
            return new RowView(zoneCode, ZoneMatchType.LIST, null, null, values, sortOrder);
        }

        public boolean hasRange() {
            return zipFrom != null && zipTo != null;
        }

        /** 前缀（匹配方式 = PREFIX 时存于 zipFrom）。 */
        public String prefix() {
            return zipFrom;
        }

        /** 本行是否命中该邮编（按本行匹配方式判定）；配置不全的行（空区间/空前缀/空清单）永不命中。 */
        public boolean matches(String zip) {
            if (zip == null) {
                return false;
            }
            return switch (matchType) {
                case RANGE -> contains(zip);
                case PREFIX -> prefix() != null && !prefix().isBlank()
                        && zip.length() >= prefix().length()
                        && zip.regionMatches(true, 0, prefix(), 0, prefix().length());
                case LIST -> listValues.stream().anyMatch(v -> v.equals(zip.trim()));
            };
        }

        public boolean contains(String zip) {
            return hasRange() && zip != null
                    && compareZip(zip, zipFrom) >= 0 && compareZip(zip, zipTo) <= 0;
        }

        /** 段宽（越小越具体）；非数字邮编按字符串跨度兜底。 */
        public BigDecimal width() {
            try {
                return new BigDecimal(zipTo).subtract(new BigDecimal(zipFrom));
            } catch (NumberFormatException e) {
                return BigDecimal.valueOf((long) zipTo.length() - zipFrom.length()
                        + (long) Integer.MAX_VALUE);
            }
        }

        /** 命中时的代表值（calc_trace 用）：前缀行 = 命中的前缀；区间/清单行 = 邮编本身。 */
        public String matchedValue(String zip) {
            return matchType == ZoneMatchType.PREFIX ? prefix() : zip;
        }
    }

    /** 命中明细：命中行 + 匹配方式 + 命中值（规格 §7.4：calc_trace 须记录三者）。 */
    public record Match(RowView row, String matchedValue) {
    }

    private ZoneMatcher() {
    }

    /** 邮编比较：同为数字串按数值序（定长邮编下与字符串序一致），否则字符串序。 */
    static int compareZip(String a, String b) {
        if (isNumeric(a) && isNumeric(b)) {
            return new BigDecimal(a).compareTo(new BigDecimal(b));
        }
        return a.compareTo(b);
    }

    private static boolean isNumeric(String s) {
        return s != null && !s.isEmpty() && s.chars().allMatch(Character::isDigit);
    }

    /** 方式优先级：清单精确（0）> 前缀（1）> 区间（2）。 */
    private static int typeRank(RowView r) {
        return switch (r.matchType()) {
            case LIST -> 0;
            case PREFIX -> 1;
            case RANGE -> 2;
        };
    }

    /**
     * 具体度比较（同方式内）：前缀比长度（长者优先）；区间比段宽（窄者优先）；清单同为精确命中不分高下。
     * 跨方式先比方式优先级；最终以行序兜底。
     */
    private static final Comparator<RowView> SPECIFICITY = (a, b) -> {
        int byType = Integer.compare(typeRank(a), typeRank(b));
        if (byType != 0) {
            return byType;
        }
        if (a.matchType() == ZoneMatchType.PREFIX) {
            int byLength = Integer.compare(b.prefix().length(), a.prefix().length());
            if (byLength != 0) {
                return byLength;
            }
        } else if (a.matchType() == ZoneMatchType.RANGE) {
            int byWidth = a.width().compareTo(b.width());
            if (byWidth != 0) {
                return byWidth;
            }
        }
        return Integer.compare(a.sortOrder(), b.sortOrder());
    };

    /** 最具体优先命中；无命中返回空（未分区，落点口径见规格 §7.4）。 */
    public static Optional<RowView> match(List<RowView> rows, String zip) {
        return matchDetail(rows, zip).map(Match::row);
    }

    /** 命中明细（行 + 匹配方式 + 命中值），供 calc_trace 记录。 */
    public static Optional<Match> matchDetail(List<RowView> rows, String zip) {
        if (zip == null) {
            return Optional.empty();
        }
        return rows.stream()
                .filter(r -> r.matches(zip))
                .min(SPECIFICITY)
                .map(r -> new Match(r, r.matchedValue(zip)));
    }
}
