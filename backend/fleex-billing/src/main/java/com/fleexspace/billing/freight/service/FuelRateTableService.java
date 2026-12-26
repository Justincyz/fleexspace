package com.fleexspace.billing.freight.service;

import com.fleexspace.billing.freight.domain.FuelRateRow;
import com.fleexspace.billing.freight.domain.FuelRateTable;
import com.fleexspace.billing.freight.repo.FuelRateRowRepository;
import com.fleexspace.billing.freight.repo.FuelRateTableRepository;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 外挂燃油费率表（规格 §7.5，P0002）：费率行**只追加不改已生效行**——历史试算/实扣在计费时把
 * 费率×折扣快照写入 calc_trace，费率表后续任何变更不回改历史（TC-WP08-039 防漂移）。
 */
@Service
public class FuelRateTableService {

    private final FuelRateTableRepository tableRepository;
    private final FuelRateRowRepository rowRepository;

    public FuelRateTableService(FuelRateTableRepository tableRepository, FuelRateRowRepository rowRepository) {
        this.tableRepository = tableRepository;
        this.rowRepository = rowRepository;
    }

    @Transactional
    public FuelRateTable createTable(Long tenantId, String sourceCode, String name, String operator) {
        FuelRateTable table = new FuelRateTable();
        table.setTenantId(tenantId);
        table.setSourceCode(sourceCode);
        table.setName(name);
        table.setCreatedBy(operator);
        table.setUpdatedBy(operator);
        return tableRepository.save(table);
    }

    /** 开放区间（无截止日）哨兵：period_to 列 NOT NULL，迁移 V20261206175103 定案以
     * 9999-12-31 哨兵行表达开放区间，covers 语义不变。 */
    public static final LocalDate OPEN_ENDED_SENTINEL = LocalDate.of(9999, 12, 31);

    /** 追加费率行：与已有行区间重叠 → 拦截（防同日双费率歧义）；已生效行不可改不可删（无对应方法）。 */
    @Transactional
    public FuelRateRow appendRow(Long tenantId, Long tableId, LocalDate periodFrom, LocalDate periodTo,
                                 BigDecimal ratePct, String operator) {
        // 深挖二十九轮：锁费率表父行后扫描重叠再插入——无锁两路同扫空窗双落重叠行。
        tableRepository.findByTenantIdAndIdLocked(tenantId, tableId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "燃油费率表不存在"));
        // D-20-01 同类排查：periodTo 省略 = 开放区间，服务层按迁移定案口径落哨兵值，
        // 不许直传 null 落 NOT NULL 列回 500。
        LocalDate effectiveTo = periodTo == null ? OPEN_ENDED_SENTINEL : periodTo;
        // 深挖二十三轮：ratePct 必填非负（此前负值放行、服务直调 null 引擎 NPE）
        FreightParamValidator.requirePresentNonNegative("燃油费率行", "费率", ratePct);
        if (periodFrom == null || effectiveTo.isBefore(periodFrom)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "费率行生效区间非法");
        }
        for (FuelRateRow existing : rowRepository.findByTenantIdAndTableId(tenantId, tableId)) {
            boolean overlap = !periodFrom.isAfter(existing.getPeriodTo() == null
                    ? OPEN_ENDED_SENTINEL : existing.getPeriodTo())
                    && !effectiveTo.isBefore(existing.getPeriodFrom());
            if (overlap) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "费率行区间与已有行 " + existing.getPeriodFrom() + "~" + existing.getPeriodTo()
                                + " 重叠；外挂费率表只追加不改，请以新行接续");
            }
        }
        FuelRateRow row = new FuelRateRow();
        row.setTenantId(tenantId);
        row.setTableId(tableId);
        row.setPeriodFrom(periodFrom);
        row.setPeriodTo(effectiveTo);
        row.setRatePct(ratePct);
        row.setCreatedBy(operator);
        row.setUpdatedBy(operator);
        return rowRepository.save(row);
    }

    /** 燃油费率表列表（契约缺口三面，frontend §103）：租户维度、id 升序，费率行走 rows 面。 */
    @Transactional(readOnly = true)
    public List<FuelRateTable> listTables(Long tenantId) {
        return tableRepository.findByTenantIdOrderByIdAsc(tenantId);
    }

    /** 燃油费率段回读（剩余契约面补齐）：periodFrom 升序；费率表不存在/他租户回 400 明示，不以空列冒充无段。 */
    @Transactional(readOnly = true)
    public List<FuelRateRow> rows(Long tenantId, Long tableId) {
        tableRepository.findByTenantIdAndId(tenantId, tableId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "燃油费率表不存在"));
        return rowRepository.findByTenantIdAndTableIdOrderByPeriodFromAsc(tenantId, tableId);
    }

    /** 计费日命中的费率行（引擎取用后快照进 trace）。 */
    @Transactional(readOnly = true)
    public Optional<FuelRateRow> rateFor(Long tenantId, Long tableId, LocalDate date) {
        if (tableId == null || date == null) {
            return Optional.empty();
        }
        return rowRepository.findByTenantIdAndTableId(tenantId, tableId).stream()
                .filter(r -> r.covers(date))
                .findFirst();
    }
}
