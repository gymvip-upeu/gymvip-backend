package com.gymvip.repository;

import com.gymvip.security.TenantScopeResolver;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Looks up opening balances only within the branch already authorized for this import row. */
public record ImportInventoryRepository(JdbcTemplate jdbc) {
    public record Opening(UUID id,boolean initialized) {}

    public Opening find(UUID branch,String barcode,boolean lock) {
        var products=jdbc.query("""
                SELECT id,stock FROM supplements
                WHERE COALESCE(branch_id,CAST(? AS uuid))=? AND barcode=?
                ORDER BY id LIMIT 2
                """+(lock ? " FOR UPDATE" : ""),
                (rs,n)->new Opening(rs.getObject("id",UUID.class),rs.getInt("stock")!=0),
                TenantScopeResolver.DEFAULT_BRANCH_ID,branch,barcode);
        if(products.size()!=1) throw new IllegalArgumentException("El código de barras debe identificar un solo suplemento en la sede.");
        var product=products.getFirst();
        if(product.initialized()) return product;
        // A separate statement observes movements committed while waiting for the product lock.
        boolean history=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM supplement_stock_movements WHERE supplement_id=?)
                    OR EXISTS(SELECT 1 FROM inventory_movements WHERE branch_id=? AND supplement_id=?)
                """,Boolean.class,product.id(),branch,product.id()));
        return new Opening(product.id(),history);
    }
}
