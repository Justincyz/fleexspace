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
 * OMS 客户内角色（规格 §4.1）：菜单权限，属客户内账号体系，与平台侧角色相互独立。
 */
@Entity
@Table(name = "oms_role",
        uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "customer_id", "name"}))
public class OmsRole extends BaseEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(nullable = false, length = 64)
    private String name;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "oms_role_menu_permissions",
            joinColumns = @JoinColumn(name = "role_id"))
    @Column(name = "permission_node", length = 128)
    private Set<String> menuPermissions = new HashSet<>();

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Set<String> getMenuPermissions() { return menuPermissions; }
    public void setMenuPermissions(Set<String> p) { this.menuPermissions = p; }
}
