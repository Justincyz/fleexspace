package com.fleexspace.billing.freight.service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 分区匹配（规格 §7.4 复刻修正）：**最具体优先**——
 * 领星原行为按行序首命中、无邮编范围行作全国通配，会把具体邮编吞掉误计低价（批次 O 缺陷）；
 * 复刻口径：① 无范围行（zipFrom/zipTo 为空）不参与匹配（保存时另行报警）；
 * ② 命中行中取邮编段最窄者（范围宽度最小）；③ 宽度相同取行序最小者。
 * 哨兵段 00000-00000 是普通行：只命中字面邮编 00000（TC-WP08-007/008）。
 */
public final class ZoneMatcher {

    /** 分区行的统一视图（分区方案行与物流费快照行共用）。 */
    public record RowView(String zoneCode, String zipFrom, String zipTo, int sortOrder) {

        public boolean hasRange() {
            return zipFrom != null && zipTo != null;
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

    /** 最具体优先命中；无命中返回空（未分区，落点口径见规格 §7.4）。 */
    public static Optional<RowView> match(List<RowView> rows, String zip) {
        if (zip == null) {
            return Optional.empty();
        }
        return rows.stream()
                .filter(r -> r.contains(zip))
                .min(Comparator.comparing(RowView::width).thenComparingInt(RowView::sortOrder));
    }
}
