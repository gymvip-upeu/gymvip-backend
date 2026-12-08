package com.gymvip.service;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;

/** Called only inside the notice transaction. Stores identities, never a provider token. */
public final class SchedulePushQueue {
    private SchedulePushQueue(){}
    static void staff(JdbcTemplate jdbc,UUID event,UUID account){
        if(account==null)return;
        jdbc.update("""
            INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,inbox_item_id,owner_account_id)
            VALUES (?,?,'PUSH_SCHEDULE',?,'GYM VIP','Cambio de horario disponible',?,?)
            ON CONFLICT(idempotency_key) DO NOTHING
            """,UUID.randomUUID(),"schedule_notice_"+event,account.toString(),"schedule:"+event,account);
    }
}
