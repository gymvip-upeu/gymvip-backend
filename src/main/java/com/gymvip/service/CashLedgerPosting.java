package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.util.UUID;

/** Transactional ledger helper: caller must hold the order transaction; never calls a payment provider. */
public final class CashLedgerPosting {
    private final JdbcTemplate jdbc;
    public CashLedgerPosting(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public UUID lockOpenSandbox(UUID branch) {
        var ids=jdbc.query("SELECT id FROM cash_registers WHERE branch_id=? AND status='ABIERTA' AND payment_environment='SANDBOX' FOR UPDATE",
                (rs,n)->rs.getObject(1,UUID.class),branch);
        if(ids.size()!=1) throw new ConflictException("Abre una caja de prueba en esta sede antes de registrar la venta POS.");
        return ids.getFirst();
    }

    public void postPos(UUID orderId,BigDecimal verifiedAmount,String actor) {
        new OrderPaymentLedger(jdbc).recordManual(orderId,verifiedAmount,actor,null);
    }
}