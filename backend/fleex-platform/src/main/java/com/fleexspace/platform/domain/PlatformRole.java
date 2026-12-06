package com.fleexspace.platform.domain;

import com.fleexspace.common.domain.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.util.HashSet;
import java.util.Set;

/**
 * 平台侧角色（规格 §4.1）：OMP 与 WMS 两棵独立权限树，节点到按钮级。
 * WP-01 只建骨架：权限节点以字符串集合存（一期按页面集录入，全量 1,275 节点随各期补齐）。
 */
@Entity
@Table(name = "platform_role",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "name"}))
public class PlatformRole extends BaseEntity {

    @Column(nullable = false, length = 64)
    private String name;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "platform_role_omp_permissions",
            joinColumns = @JoinColumn(name = "role_id"))
    @Column(name = "permission_node", length = 128)
    private Set<String> ompPermissions = new HashSet<>();

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "platform_role_wms_permissions",
            joinColumns = @JoinColumn(name = "role_id"))
    @Column(name = "permission_node", length = 128)
    private Set<String> wmsPermissions = new HashSet<>();

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Set<String> getOmpPermissions() { return ompPermissions; }
    public void setOmpPermissions(Set<String> p) { this.ompPermissions = p; }
    public Set<String> getWmsPermissions() { return wmsPermissions; }
    public void setWmsPermissions(Set<String> p) { this.wmsPermissions = p; }
}
