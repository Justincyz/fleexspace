package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.WorkTicket;
import com.fleexspace.masterdata.domain.WorkTicketReply;
import com.fleexspace.masterdata.repo.CustomerRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.masterdata.repo.WorkTicketReplyRepository;
import com.fleexspace.masterdata.repo.WorkTicketRepository;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.service.AuditService;
import com.fleexspace.platform.service.OmsAccountService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工单服务（深挖三十六轮立项）：OMS 客户建单（账号定归属、不接受自报
 * customerId 扩权，他人单 404）、OMP 监管分派/流转、WMS 仓内处理（只见
 * 本仓工单）。状态机：OPEN→IN_PROGRESS→WAITING_CUSTOMER→IN_PROGRESS→
 * RESOLVED→CLOSED，CANCELLED 仅运营自非终态取消；解决须结论（异常必有
 * 落点）；回复自动流转：运营/仓内回复 OPEN→IN_PROGRESS，客户回复
 * WAITING_CUSTOMER→IN_PROGRESS；终态不可回复/流转。写动作全落审计。
 */
@Service
public class WorkTicketService {

    public record TicketPage(List<WorkTicket> items, long total, int page, int size) {
    }

    public record TicketDetail(WorkTicket ticket, List<WorkTicketReply> replies) {
    }

    public record CreateCommand(Long customerId, Long warehouseId, WorkTicket.Category category,
                                WorkTicket.Priority priority, String title, String description,
                                String relatedDocNo) {
    }

    private static final Map<WorkTicket.Status, Set<WorkTicket.Status>> TRANSITIONS = Map.of(
            WorkTicket.Status.OPEN, Set.of(WorkTicket.Status.IN_PROGRESS,
                    WorkTicket.Status.WAITING_CUSTOMER, WorkTicket.Status.CANCELLED),
            WorkTicket.Status.IN_PROGRESS, Set.of(WorkTicket.Status.WAITING_CUSTOMER,
                    WorkTicket.Status.RESOLVED, WorkTicket.Status.CANCELLED),
            WorkTicket.Status.WAITING_CUSTOMER, Set.of(WorkTicket.Status.IN_PROGRESS,
                    WorkTicket.Status.RESOLVED, WorkTicket.Status.CANCELLED),
            WorkTicket.Status.RESOLVED, Set.of(WorkTicket.Status.CLOSED,
                    WorkTicket.Status.IN_PROGRESS),
            WorkTicket.Status.CLOSED, Set.of(),
            WorkTicket.Status.CANCELLED, Set.of());

    private final WorkTicketRepository ticketRepository;
    private final WorkTicketReplyRepository replyRepository;
    private final CustomerRepository customerRepository;
    private final WarehouseRepository warehouseRepository;
    private final SequenceAllocator sequenceAllocator;
    private final OmsAccountService omsAccountService;
    private final AuditService auditService;

    public WorkTicketService(WorkTicketRepository ticketRepository,
                             WorkTicketReplyRepository replyRepository,
                             CustomerRepository customerRepository,
                             WarehouseRepository warehouseRepository,
                             SequenceAllocator sequenceAllocator,
                             OmsAccountService omsAccountService,
                             AuditService auditService) {
        this.ticketRepository = ticketRepository;
        this.replyRepository = replyRepository;
        this.customerRepository = customerRepository;
        this.warehouseRepository = warehouseRepository;
        this.sequenceAllocator = sequenceAllocator;
        this.omsAccountService = omsAccountService;
        this.auditService = auditService;
    }

    @Transactional
    public WorkTicket createForCustomer(Long tenantId, String account, CreateCommand cmd) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return create(tenantId, new CreateCommand(acc.getCustomerId(), cmd.warehouseId(),
                cmd.category(), cmd.priority(), cmd.title(), cmd.description(), cmd.relatedDocNo()),
                WorkTicket.Source.OMS, account);
    }

    @Transactional
    public WorkTicket createByOperator(Long tenantId, CreateCommand cmd, String operator) {
        if (cmd.customerId() == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "运营代建工单须指定客户");
        }
        return create(tenantId, cmd, WorkTicket.Source.OMP, operator);
    }

    private WorkTicket create(Long tenantId, CreateCommand cmd, WorkTicket.Source source,
                              String actor) {
        if (cmd.title() == null || cmd.title().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "工单标题不能为空");
        }
        customerRepository.findByTenantIdAndId(tenantId, cmd.customerId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "客户不存在: " + cmd.customerId()));
        if (cmd.warehouseId() != null) {
            warehouseRepository.findByTenantIdAndId(tenantId, cmd.warehouseId())
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "仓库不存在: " + cmd.warehouseId()));
        }
        WorkTicket ticket = new WorkTicket();
        ticket.setTenantId(tenantId);
        ticket.setDocNo(nextDocNo(tenantId));
        ticket.setCustomerId(cmd.customerId());
        ticket.setWarehouseId(cmd.warehouseId());
        ticket.setCategory(cmd.category() == null ? WorkTicket.Category.GENERAL : cmd.category());
        ticket.setPriority(cmd.priority() == null ? WorkTicket.Priority.NORMAL : cmd.priority());
        ticket.setStatus(WorkTicket.Status.OPEN);
        ticket.setSource(source);
        ticket.setTitle(cmd.title().trim());
        ticket.setDescription(cmd.description());
        ticket.setRelatedDocNo(cmd.relatedDocNo());
        ticket.setCreatedBy(actor);
        ticket.setUpdatedBy(actor);
        ticket = ticketRepository.save(ticket);
        auditService.record(tenantId, source.name(), actor, "WORK_TICKET_CREATED",
                "WORK_TICKET", String.valueOf(ticket.getId()),
                ticket.getDocNo() + " " + ticket.getTitle());
        return ticket;
    }

    @Transactional(readOnly = true)
    public TicketPage page(Long tenantId, WorkTicket.Status status, Long customerId,
                           Long warehouseId, String keyword, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "分页参数非法：page 须 ≥ 0、size 须在 1~200 之间");
        }
        String pattern = keyword == null || keyword.isBlank()
                ? null : "%" + escapeLike(keyword.trim().toLowerCase()) + "%";
        Page<WorkTicket> result = ticketRepository.pageTickets(tenantId, status, customerId,
                warehouseId, pattern, PageRequest.of(page, size));
        return new TicketPage(result.getContent(), result.getTotalElements(), page, size);
    }

    @Transactional(readOnly = true)
    public TicketPage pageForCustomer(Long tenantId, String account, WorkTicket.Status status,
                                      int page, int size) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        return page(tenantId, status, acc.getCustomerId(), null, null, page, size);
    }

    @Transactional(readOnly = true)
    public TicketDetail detail(Long tenantId, Long ticketId) {
        WorkTicket ticket = require(tenantId, ticketId);
        return new TicketDetail(ticket,
                replyRepository.findByTenantIdAndTicketIdOrderByIdAsc(tenantId, ticketId));
    }

    @Transactional(readOnly = true)
    public TicketDetail detailForCustomer(Long tenantId, String account, Long ticketId) {
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        WorkTicket ticket = require(tenantId, ticketId);
        if (!ticket.getCustomerId().equals(acc.getCustomerId())) {
            throw notFound(ticketId);
        }
        return detail(tenantId, ticketId);
    }

    @Transactional(readOnly = true)
    public TicketDetail detailForWarehouse(Long tenantId, Long warehouseId, Long ticketId) {
        WorkTicket ticket = require(tenantId, ticketId);
        if (!warehouseId.equals(ticket.getWarehouseId())) {
            throw notFound(ticketId);
        }
        return detail(tenantId, ticketId);
    }

    @Transactional
    public WorkTicket assign(Long tenantId, Long ticketId, String assignee, String operator) {
        if (assignee == null || assignee.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "分派处理人不能为空");
        }
        WorkTicket ticket = requireLocked(tenantId, ticketId);
        requireNotTerminal(ticket);
        ticket.setAssignee(assignee.trim());
        ticket.setUpdatedBy(operator);
        ticket = ticketRepository.save(ticket);
        auditService.record(tenantId, "OMP", operator, "WORK_TICKET_ASSIGNED",
                "WORK_TICKET", String.valueOf(ticketId), "assignee=" + ticket.getAssignee());
        return ticket;
    }

    @Transactional
    public WorkTicket reply(Long tenantId, Long ticketId, WorkTicketReply.AuthorEnd end,
                            String author, String content) {
        if (content == null || content.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "回复内容不能为空");
        }
        WorkTicket ticket = requireLocked(tenantId, ticketId);
        requireNotTerminal(ticket);
        WorkTicketReply reply = new WorkTicketReply();
        reply.setTenantId(tenantId);
        reply.setTicketId(ticketId);
        reply.setAuthorEnd(end);
        reply.setAuthorAccount(author);
        reply.setContent(content.trim());
        reply.setCreatedBy(author);
        reply.setUpdatedBy(author);
        replyRepository.save(reply);
        if (end == WorkTicketReply.AuthorEnd.OMS
                && ticket.getStatus() == WorkTicket.Status.WAITING_CUSTOMER) {
            ticket.setStatus(WorkTicket.Status.IN_PROGRESS);
        } else if (end != WorkTicketReply.AuthorEnd.OMS
                && ticket.getStatus() == WorkTicket.Status.OPEN) {
            ticket.setStatus(WorkTicket.Status.IN_PROGRESS);
        }
        ticket.setUpdatedBy(author);
        ticket = ticketRepository.save(ticket);
        auditService.record(tenantId, end.name(), author, "WORK_TICKET_REPLIED",
                "WORK_TICKET", String.valueOf(ticketId), ticket.getDocNo());
        return ticket;
    }

    @Transactional
    public WorkTicket replyForCustomer(Long tenantId, String account, Long ticketId,
                                       String content) {
        detailForCustomer(tenantId, account, ticketId);
        return reply(tenantId, ticketId, WorkTicketReply.AuthorEnd.OMS, account, content);
    }

    @Transactional
    public WorkTicket replyForWarehouse(Long tenantId, Long warehouseId, Long ticketId,
                                        String operator, String content) {
        detailForWarehouse(tenantId, warehouseId, ticketId);
        return reply(tenantId, ticketId, WorkTicketReply.AuthorEnd.WMS, operator, content);
    }

    @Transactional
    public WorkTicket transition(Long tenantId, Long ticketId, WorkTicket.Status target,
                                 String resolution, String actorEnd, String actor) {
        if (target == null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "目标状态不能为空");
        }
        WorkTicket ticket = requireLocked(tenantId, ticketId);
        if (!TRANSITIONS.get(ticket.getStatus()).contains(target)) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "工单状态不可由 " + ticket.getStatus() + " 流转至 " + target);
        }
        if (target == WorkTicket.Status.RESOLVED) {
            if (resolution == null || resolution.isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        "解决工单须填写结论（处置必有落点）");
            }
            ticket.setResolution(resolution.trim());
            ticket.setResolvedAt(Instant.now());
        }
        if (target == WorkTicket.Status.CLOSED || target == WorkTicket.Status.CANCELLED) {
            ticket.setClosedAt(Instant.now());
        }
        ticket.setStatus(target);
        ticket.setUpdatedBy(actor);
        ticket = ticketRepository.save(ticket);
        auditService.record(tenantId, actorEnd, actor, "WORK_TICKET_STATUS",
                "WORK_TICKET", String.valueOf(ticketId),
                ticket.getDocNo() + " -> " + target);
        return ticket;
    }

    @Transactional
    public WorkTicket closeForCustomer(Long tenantId, String account, Long ticketId) {
        detailForCustomer(tenantId, account, ticketId);
        return transition(tenantId, ticketId, WorkTicket.Status.CLOSED, null, "OMS", account);
    }

    /**
     * 满意度评价（深挖三十七轮）：客户对已解决/已关闭工单一次评价 1~5 分，
     * 定版不可改（重复评价明示拒绝）；未解决不可评价，他人单 404。行锁串行化
     * 防并发双评；评价落审计（分数入 detail，评语不入审计）。
     */
    @Transactional
    public WorkTicket rateForCustomer(Long tenantId, String account, Long ticketId,
                                      Integer score, String comment) {
        if (score == null || score < 1 || score > 5) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "满意度评分须在 1~5 之间");
        }
        OmsAccount acc = omsAccountService.getAccount(tenantId, account);
        WorkTicket ticket = requireLocked(tenantId, ticketId);
        if (!ticket.getCustomerId().equals(acc.getCustomerId())) {
            throw notFound(ticketId);
        }
        if (ticket.getStatus() != WorkTicket.Status.RESOLVED
                && ticket.getStatus() != WorkTicket.Status.CLOSED) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "工单未解决（" + ticket.getStatus() + "），不可评价");
        }
        if (ticket.getSatisfactionScore() != null) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "工单已评价（" + ticket.getSatisfactionScore() + " 分），评价定版不可改");
        }
        ticket.setSatisfactionScore(score);
        ticket.setSatisfactionComment(comment == null || comment.isBlank()
                ? null : comment.trim());
        ticket.setRatedAt(Instant.now());
        ticket.setRatedBy(account);
        ticket.setUpdatedBy(account);
        ticket = ticketRepository.save(ticket);
        auditService.record(tenantId, "OMS", account, "WORK_TICKET_RATED",
                "WORK_TICKET", String.valueOf(ticketId),
                ticket.getDocNo() + " score=" + score);
        return ticket;
    }

    private WorkTicket require(Long tenantId, Long ticketId) {
        return ticketRepository.findByTenantIdAndId(tenantId, ticketId)
                .orElseThrow(() -> notFound(ticketId));
    }

    private WorkTicket requireLocked(Long tenantId, Long ticketId) {
        return ticketRepository.findByTenantIdAndIdLocked(tenantId, ticketId)
                .orElseThrow(() -> notFound(ticketId));
    }

    private BizException notFound(Long ticketId) {
        return new BizException(ErrorCode.NOT_FOUND, "工单不存在: " + ticketId);
    }

    private void requireNotTerminal(WorkTicket ticket) {
        if (ticket.isTerminal()) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "工单已终态（" + ticket.getStatus() + "），不可再操作");
        }
    }

    private String nextDocNo(Long tenantId) {
        return "WO" + String.format("%08d", sequenceAllocator.next(tenantId, "WORK_TICKET"));
    }

    private String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
