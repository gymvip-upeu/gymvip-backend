package com.gymvip.service;

import com.gymvip.repository.MembershipAccessRepository;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

/** Own-account projection, deliberately without evidence, relatives' names or staff operations. */
@Service
public class OwnMembershipAccessService {
    private final MemberWorkspaceService members;
    private final MembershipAccessRepository records;
    private final TenantScopeResolver tenants;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    public OwnMembershipAccessService(MemberWorkspaceService members, MembershipAccessRepository records, TenantScopeResolver tenants, JdbcTemplate jdbc, Clock clock) {
        this.members=members; this.records=records; this.tenants=tenants; this.jdbc=jdbc; this.clock=clock;
    }
    public record Period(UUID id,String planName,String mode,LocalDate startDate,LocalDate endExclusive,boolean paid,
                         boolean cancelled,boolean beneficiary,boolean eligibleToday,int maxMembers,Integer assignedMembers,
                         Integer includedSessions,Integer usedSessions,Integer remainingSessions) {}
    public record Summary(UUID accountId,UUID organizationId,UUID branchId,String branchName,LocalDate asOfDate,String generatedAt,
                          LocalDate studentValidUntil,List<Period> periods,boolean historyLimited) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Summary summary(Authentication auth) {
        var actor=tenants.resolveActor(auth);
        if(actor.getRoles()==null || actor.getRoles().isEmpty() || actor.getRoles().stream().anyMatch(role->!"CLIENTE".equals(role)) || members.mustChange(auth.getName()))
            throw new AccessDeniedException("Consulta disponible para tu cuenta de socio después de activar el acceso.");
        UUID clientId=members.ownClient(auth.getName());
        var client=records.client(clientId);
        var scope=tenants.memberScope(actor,client.branchId());
        LocalDate today=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        var eligible=new HashSet<>(jdbc.query("SELECT period_id FROM membership_access_periods WHERE client_id=? AND branch_id=? AND eligible AND start_date<=? AND end_date>? AND (remaining_sessions IS NULL OR remaining_sessions>0)",
                (r,n)->r.getObject(1,UUID.class),clientId,scope.branchId(),today,today));
        var own=records.periods(clientId);
        var beneficiary=records.beneficiaryPeriods(clientId);
        Map<UUID,Long> family=new HashMap<>();
        jdbc.query("""
                SELECT f.period_id,COUNT(*) FROM membership_family_members f
                WHERE f.revoked_at IS NULL AND f.period_id IN (
                  SELECT p.id FROM membership_periods p JOIN memberships m ON m.id=p.membership_id
                  WHERE m.client_id=? ORDER BY p.start_date DESC,p.id LIMIT 30)
                GROUP BY f.period_id
                """, row -> { family.put(row.getObject(1,UUID.class),row.getLong(2)); },clientId);
        var all=new LinkedHashMap<UUID,MembershipAccessRepository.Period>();
        own.forEach(p->all.put(p.id(),p));beneficiary.forEach(p->all.putIfAbsent(p.id(),p));
        var periods=all.values().stream().sorted(Comparator.comparing(MembershipAccessRepository.Period::startDate).reversed().thenComparing(MembershipAccessRepository.Period::id))
                .map(p->new Period(p.id(),p.planName(),p.accessTerms().mode().name(),p.startDate(),p.endExclusive(),p.paid(),p.cancelled(),p.beneficiary(),eligible.contains(p.id()),
                        p.accessTerms().maxMembers(),!p.beneficiary() && p.accessTerms().mode()==com.gymvip.model.PlanAccessTerms.Mode.FAMILY?Math.toIntExact(family.getOrDefault(p.id(),0L)+1):null,
                        p.accessTerms().includedSessions(),p.usedSessions(),p.remainingSessions())).toList();
        var student=records.currentStudent(clientId).orElse(null);
        String branchName=jdbc.queryForObject("SELECT name FROM branches WHERE id=? AND organization_id=?",String.class,scope.branchId(),scope.organizationId());
        return new Summary(actor.getId(),scope.organizationId(),scope.branchId(),branchName,today,clock.instant().toString(),student==null?null:student.validUntil(),periods,own.size()==30 || beneficiary.size()==30);
    }
}
