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

    /** 追加费率行：与已有行区间重叠 → 拦截（防同日双费率歧义）；已生效行不可改不可删（无对应方法）。 */
    @Transactional
    public FuelRateRow appendRow(Long tenantId, Long tableId, LocalDate periodFrom, LocalDate periodTo,
                                 BigDecimal ratePct, String operator) {
        tableRepository.findByTenantIdAndId(tenantId, tableId)
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "燃油费率表不存在"));
        if (periodFrom == null || (periodTo != null && periodTo.isBefore(periodFrom))) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "费率行生效区间非法");
        }
        for (FuelRateRow existing : rowRepository.findByTenantIdAndTableId(tenantId, tableId)) {
            boolean overlap = !periodFrom.isAfter(existing.getPeriodTo() == null
                    ? LocalDate.MAX : existing.getPeriodTo())
                    && !(periodTo != null && periodTo.isBefore(existing.getPeriodFrom()));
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
        row.setPeriodTo(periodTo);
        row.setRatePct(ratePct);
        row.setCreatedBy(operator);
        row.setUpdatedBy(operator);
        return rowRepository.save(row);
    }

    @Transactional(readOnly = true)
    public List<FuelRateRow> rows(Long tenantId, Long tableId) {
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
