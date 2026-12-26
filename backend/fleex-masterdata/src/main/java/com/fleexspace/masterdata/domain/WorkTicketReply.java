package com.fleexspace.masterdata.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** 工单回复线程（深挖三十六轮）：三端回复同线程留痕，作者端别+账号明示。 */
@Entity
@Table(name = "md_work_ticket_reply")
public class WorkTicketReply extends BaseEntity {

    public enum AuthorEnd { OMS, OMP, WMS }

    @Column(name = "ticket_id", nullable = false)
    private Long ticketId;

    @Enumerated(EnumType.STRING)
    @Column(name = "author_end", nullable = false, length = 8)
    private AuthorEnd authorEnd;

    @Column(name = "author_account", nullable = false, length = 64)
    private String authorAccount;

    @Column(nullable = false, length = 4000)
    private String content;

    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long v) { this.ticketId = v; }
    public AuthorEnd getAuthorEnd() { return authorEnd; }
    public void setAuthorEnd(AuthorEnd v) { this.authorEnd = v; }
    public String getAuthorAccount() { return authorAccount; }
    public void setAuthorAccount(String v) { this.authorAccount = v; }
    public String getContent() { return content; }
    public void setContent(String v) { this.content = v; }
}
