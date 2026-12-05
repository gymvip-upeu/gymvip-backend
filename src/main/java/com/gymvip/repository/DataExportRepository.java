package com.gymvip.repository;

import com.gymvip.dto.DataExportDtos.Member;
import com.gymvip.dto.DataExportDtos.Staff;
import com.gymvip.dto.DataExportDtos.Inventory;
import com.gymvip.dto.DataExportDtos.Asset;
import com.gymvip.dto.DataExportDtos.Kardex;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import com.gymvip.model.DataImportPolicy.Scope;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Arrays;

@Repository
public class DataExportRepository {
    private final JdbcTemplate jdbc;
    private static final String FROM="""
            FROM clients c JOIN branches b ON b.id=c.branch_id JOIN organizations o ON o.id=b.organization_id
            WHERE o.status='ACTIVO' AND b.status='ACTIVO'
              AND (CAST(? AS uuid) IS NULL OR o.id=?) AND (CAST(? AS uuid) IS NULL OR b.id=?)
            """;
    // Same primary-branch/company rules as the staff directory. Platform accounts are never company staff.
    private static final String STAFF_FROM="""
            FROM accounts a LEFT JOIN branches b ON b.id=a.primary_branch_id
            JOIN organizations o ON o.id=COALESCE(a.organization_id,b.organization_id)
            WHERE o.status='ACTIVO'
              AND (a.primary_branch_id IS NULL OR (b.organization_id=o.id AND b.status='ACTIVO'))
              AND NOT EXISTS(SELECT 1 FROM account_roles p WHERE p.account_id=a.id AND p.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA'))
              AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id IN
                ('ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE','AUDITOR','AUDITOR_EMPRESA',
                 'CONTADOR','RECURSOS_HUMANOS','RECEPCION','ENTRENADOR','CAJERO','INVENTARIO','COMPRAS',
                 'ENTRENADOR_JEFE','MARKETING','ATENCION_CLIENTE','MANTENIMIENTO'))
              AND (CAST(? AS uuid) IS NULL OR o.id=?) AND (CAST(? AS uuid) IS NULL OR b.id=?)
            """;
    // Null branch has the same explicit historical mapping as SupplementStockService.productBranch.
    private static final String INVENTORY_FROM="""
            FROM supplements s JOIN branches b ON b.id=COALESCE(s.branch_id,CAST(? AS uuid))
            JOIN organizations o ON o.id=b.organization_id
            WHERE o.status='ACTIVO' AND b.status='ACTIVO'
              AND (CAST(? AS uuid) IS NULL OR o.id=?) AND (CAST(? AS uuid) IS NULL OR b.id=?)
            """;
    private static final String ASSETS_FROM="""
            FROM gym_equipment_assets a JOIN branches b ON b.id=a.branch_id
            JOIN organizations o ON o.id=b.organization_id
            WHERE o.status='ACTIVO' AND b.status='ACTIVO'
              AND (a.organization_id IS NULL OR a.organization_id=o.id)
              AND (CAST(? AS uuid) IS NULL OR o.id=?) AND (CAST(? AS uuid) IS NULL OR b.id=?)
            """;
    private static final String KARDEX_FROM = """
            FROM inventory_movements m
            JOIN branches b ON b.id=m.branch_id
            JOIN organizations o ON o.id=b.organization_id
            JOIN supplements s ON s.id=m.supplement_id AND COALESCE(s.branch_id,CAST(? AS uuid))=b.id
            WHERE o.status='ACTIVO' AND b.status='ACTIVO'
              AND (CAST(? AS uuid) IS NULL OR o.id=?) AND (CAST(? AS uuid) IS NULL OR b.id=?)
            """;
    public DataExportRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public long count(Scope scope) {
        return jdbc.queryForObject("SELECT count(*) "+FROM,Long.class,
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
    }
    public List<Member> members(Scope scope,int limit,int offset) {
        return jdbc.query("""
                SELECT c.member_code,c.first_name,c.last_name,c.status,o.code,o.name,b.code,b.name
                """+FROM+" ORDER BY o.id,b.id,c.member_code,c.id LIMIT ? OFFSET ?",
                (rs,n)->new Member(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                        rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8)),
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId(),limit,offset);
    }
    public long countStaff(Scope scope) {
        return jdbc.queryForObject("SELECT count(*) "+STAFF_FROM,Long.class,
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
    }
    public List<Staff> staff(Scope scope,int limit,int offset) {
        return jdbc.query("""
                SELECT a.first_name,a.last_name,a.status,o.code,o.name,b.code,b.name,
                  ARRAY(SELECT r.role_id FROM account_roles r WHERE r.account_id=a.id ORDER BY r.role_id) AS staff_roles
                """+STAFF_FROM+" ORDER BY o.id,a.primary_branch_id NULLS FIRST,a.last_name NULLS FIRST,a.first_name NULLS FIRST,a.id LIMIT ? OFFSET ?",
                (rs,n)->new Staff(rs.getString(1),rs.getString(2),rs.getString(3),
                        Arrays.stream((String[])rs.getArray("staff_roles").getArray()).filter(PermissionCatalog::isStaffRole)
                                .map(PermissionCatalog::canonicalRole).distinct().sorted().toList(),
                        rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7)),
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId(),limit,offset);
    }
    public long countInventory(Scope scope) {
        return jdbc.queryForObject("SELECT count(*) "+INVENTORY_FROM,Long.class,TenantScopeResolver.DEFAULT_BRANCH_ID,
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
    }
    public List<Inventory> inventory(Scope scope,int limit,int offset) {
        return jdbc.query("""
                SELECT s.name,s.brand,s.category,s.presentation,s.stock,s.min_stock,s.price_pen,o.code,o.name,b.code,b.name
                """+INVENTORY_FROM+" ORDER BY o.id,b.id,s.name,s.brand,s.id LIMIT ? OFFSET ?",
                (rs,n)->new Inventory(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getInt(5),
                        rs.getInt(6),rs.getBigDecimal(7),rs.getString(8),rs.getString(9),rs.getString(10),rs.getString(11)),
                TenantScopeResolver.DEFAULT_BRANCH_ID,scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId(),limit,offset);
    }
    public long countAssets(Scope scope) {
        return jdbc.queryForObject("SELECT count(*) "+ASSETS_FROM,Long.class,
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
    }
    public List<Asset> assets(Scope scope,int limit,int offset) {
        return jdbc.query("""
                SELECT a.asset_code,a.name,a.category,a.brand,a.operational_status,o.code,o.name,b.code,b.name
                """+ASSETS_FROM+" ORDER BY o.id,b.id,a.asset_code,a.id LIMIT ? OFFSET ?",
                (rs,n)->new Asset(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                        rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9)),
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId(),limit,offset);
    }
    public long countKardex(Scope scope) {
        return jdbc.queryForObject("SELECT count(*) " + KARDEX_FROM, Long.class,
                TenantScopeResolver.DEFAULT_BRANCH_ID, scope.organizationId(), scope.organizationId(),
                scope.branchId(), scope.branchId());
    }

    public List<Kardex> kardex(Scope scope, int limit, int offset) {
        return jdbc.query("""
                SELECT s.name,m.movement_type,m.quantity_delta,m.stock_after,m.created_at_utc,o.code,o.name,b.code,b.name
                """ + KARDEX_FROM + " ORDER BY m.created_at_utc DESC,m.id LIMIT ? OFFSET ?",
                (rs, index) -> new Kardex(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4),
                        rs.getObject(5, LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9)),
                TenantScopeResolver.DEFAULT_BRANCH_ID, scope.organizationId(), scope.organizationId(),
                scope.branchId(), scope.branchId(), limit, offset);
    }
}
