package com.gymvip.service;

import com.gymvip.features.support.application.SupportTicketService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import com.gymvip.exception.ConflictException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class SupportTicketIsolationIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired SupportTicketService tickets;

    @Test
    void companiesAndBranchesCannotReadOrRespondToForeignTickets() {
        UUID company = company();
        UUID other = company();
        UUID branch = branch(company);
        UUID secondBranch = branch(company);
        String reporter = account(company, branch, "RECEPCION");
        String manager = account(company, branch, "ADMIN_EMPRESA");
        String colleague = account(company, secondBranch, "RECEPCION");
        String foreign = account(other, branch(other), "ADMIN_EMPRESA");
        UUID id = (UUID) tickets.create(reporter, UUID.randomUUID(), "Fallo del servicio", "La lista de reservas no se puede cargar.").get("id");

        assertEquals(1, tickets.list(manager).size());
        assertTrue(tickets.list(foreign).isEmpty());
        assertTrue(tickets.list(colleague).isEmpty());
        assertThrows(AccessDeniedException.class, () -> tickets.detail(foreign, id));
        assertThrows(AccessDeniedException.class, () -> tickets.detail(colleague, id));
        assertThrows(AccessDeniedException.class,
                () -> tickets.reply(foreign, id, UUID.randomUUID(), "Intento de respuesta ajena"));
        assertThrows(AccessDeniedException.class,
                () -> tickets.changeStatus(manager, id, "RESOLVED", "La empresa no cierra el ticket de plataforma"));
        String member = account(company, branch, "CLIENTE");
        assertThrows(AccessDeniedException.class, () -> tickets.list(member));
    }

    @Test
    void supportClaimsTicketsAndRetriesPreserveOneTicketAndOneMessage() {
        UUID company = company();
        UUID branch = branch(company);
        String manager = account(company, branch, "ADMIN_EMPRESA");
        String support = account(company, branch, "SOPORTE_PLATAFORMA");
        String otherSupport = account(company, branch, "SOPORTE_PLATAFORMA");
        String platform = account(company, branch, "SUPER_ADMIN");
        UUID requestId = UUID.randomUUID();
        UUID id = (UUID) tickets.create(manager, requestId, "Fallo de agenda", "La agenda de la sede no muestra la clase.").get("id");
        assertEquals(id, tickets.create(manager, requestId, "Fallo de agenda", "La agenda de la sede no muestra la clase.").get("id"));
        assertEquals(1, tickets.list(manager).size());
        UUID messageId = UUID.randomUUID();
        var first = tickets.reply(support, id, messageId, "Estamos revisando la agenda de la sede.");
        assertEquals(first, tickets.reply(support, id, messageId, "Estamos revisando la agenda de la sede."));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM platform_support_messages WHERE ticket_id=?", Integer.class, id));
        assertTrue(tickets.list(otherSupport).isEmpty());
        assertThrows(AccessDeniedException.class, () -> tickets.detail(otherSupport, id));
        assertEquals(id, ((java.util.Map<?, ?>) tickets.detail(platform, id).get("ticket")).get("id"));
        assertEquals("RESOLVED", tickets.changeStatus(support, id, "RESOLVED", "La agenda quedó corregida y verificada.").get("status"));
        tickets.reply(manager, id, UUID.randomUUID(), "La clase todavía no aparece al actualizar.");
        assertEquals("OPEN", ((java.util.Map<?, ?>) tickets.detail(manager, id).get("ticket")).get("status"));
    }

    @Test
    void alteredRetryPayloadFailsWithoutCreatingAnotherRecord() {
        UUID company = company();
        String manager = account(company, branch(company), "ADMIN_EMPRESA");
        UUID request = UUID.randomUUID();
        UUID ticket = (UUID) tickets.create(manager, request, "Error de acceso", "No se puede abrir la página de la agenda.").get("id");
        assertThrows(ConflictException.class,
                () -> tickets.create(manager, request, "Otro problema distinto", "No se puede abrir la página de la agenda."));
        UUID message = UUID.randomUUID();
        tickets.reply(manager, ticket, message, "Adjunto más información del problema.");
        assertThrows(ConflictException.class,
                () -> tickets.reply(manager, ticket, message, "Este contenido cambió en el reintento."));
    }

    private UUID company() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)", id, id.toString(), "Empresa de soporte");
        return id;
    }

    private UUID branch(UUID company) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)", id, company, id.toString(), "Sede de soporte");
        return id;
    }

    private String account(UUID company, UUID branch, String role) {
        UUID id = UUID.randomUUID();
        String email = id + "@example.test";
        jdbc.update("""
                INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id)
                VALUES (?,?,?,?,?)
                """, id, email, "unused-in-test", company, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
        return email;
    }
}
