package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 公告（TC-WP01-014）：富文本内容，发布后 OMS 首页可见；草稿不可见。
 */
@Entity
@Table(name = "platform_announcement")
public class Announcement extends BaseEntity {

    public enum Status { DRAFT, PUBLISHED, DISCARDED }

    @Column(nullable = false, length = 256)
    private String title;

    /** 富文本正文（HTML） */
    @Column(nullable = false, columnDefinition = "text")
    private String contentHtml;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status = Status.DRAFT;

    @Column(name = "published_at")
    private Instant publishedAt;

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getContentHtml() { return contentHtml; }
    public void setContentHtml(String contentHtml) { this.contentHtml = contentHtml; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getPublishedAt() { return publishedAt; }
    public void setPublishedAt(Instant publishedAt) { this.publishedAt = publishedAt; }
}
