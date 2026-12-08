package com.gymvip.repository;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.AccountRepository;
import com.gymvip.service.AuditService;
import com.gymvip.model.SaasCalculations;
import com.gymvip.model.SaasLicensePolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

@Repository
public class SaasPlatformRepository {

    private static final Set<String> VALID_LICENSE_STATUSES = Set.of(
            "TRIAL", "ACTIVA", "POR_VENCER", "VENCIDA", "SUSPENDIDA", "CANCELADA", "DEMO"
    );
    private static final Set<String> VALID_REQUEST_STATUSES = Set.of(
            "RECIBIDA", "EN_REVISION", "OBSERVADA", "APROBADA", "INVITACION_ENVIADA", "ACTIVADA", "RECHAZADA", "ARCHIVADA"
    );
    private static final Set<String> VALID_LEDGER_STATUSES = Set.of(
            "CALCULADA", "FACTURADA", "COBRADA", "ANULADA", "REEMBOLSADA"
    );

    private final JdbcTemplate jdbc;
    private final AccountRepository accountRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService audit;
    private final com.gymvip.security.TenantScopeResolver tenants;

    public SaasPlatformRepository(JdbcTemplate jdbc,
                                  AccountRepository accountRepository,
                                  PasswordEncoder passwordEncoder, AuditService audit) {
        this(jdbc,accountRepository,passwordEncoder,audit,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public SaasPlatformRepository(JdbcTemplate jdbc,AccountRepository accountRepository,
            PasswordEncoder passwordEncoder,AuditService audit,com.gymvip.security.TenantScopeResolver tenants) {
        this.jdbc = jdbc;
        this.accountRepository = accountRepository;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.tenants = tenants;
    }

    public Map<String, Object> getGlobalPlatformMetrics() {
        List<Map<String, Object>> licenseRows = jdbc.queryForList(
                "SELECT l.status, COUNT(*) AS cnt, COALESCE(SUM(p.monthly_fee_pen), 0) AS mrr_pen " +
                        "FROM saas_licenses l JOIN saas_plans p ON p.id = l.saas_plan_id " +
                        "GROUP BY l.status"
        );
        Map<String, Long> licensesByStatus = new LinkedHashMap<>();
        BigDecimal platformMrrPen = BigDecimal.ZERO;
        long totalLicensedOrgs = 0;
        for (Map<String, Object> row : licenseRows) {
            String st = String.valueOf(row.get("status"));
            long cnt = ((Number) row.get("cnt")).longValue();
            licensesByStatus.put(st, cnt);
            totalLicensedOrgs += cnt;
            if ("ACTIVA".equals(st) || "POR_VENCER".equals(st)) {
                platformMrrPen = platformMrrPen.add(new BigDecimal(String.valueOf(row.get("mrr_pen"))));
            }
        }

        Map<String, Object> commissionSummary = jdbc.queryForMap(
                "SELECT " +
                        "COALESCE(SUM(CASE WHEN ledger_status IN ('CALCULADA','FACTURADA','COBRADA') THEN gross_amount_pen WHEN operation_type='MEMBERSHIP_REFUND' AND ledger_status='REEMBOLSADA' THEN -gross_amount_pen ELSE 0 END), 0) AS gyms_gross_volume_pen, " +
                        "COALESCE(SUM(CASE WHEN ledger_status IN ('CALCULADA','FACTURADA','COBRADA') THEN gateway_fee_pen WHEN operation_type='MEMBERSHIP_REFUND' AND ledger_status='REEMBOLSADA' THEN -gateway_fee_pen ELSE 0 END), 0) AS gateway_fees_pen, " +
                        "COALESCE(SUM(CASE WHEN ledger_status IN ('CALCULADA','FACTURADA','COBRADA') THEN platform_commission_pen WHEN operation_type='MEMBERSHIP_REFUND' AND ledger_status='REEMBOLSADA' THEN -platform_commission_pen ELSE 0 END), 0) AS platform_commissions_pen, " +
                        "COALESCE(SUM(CASE WHEN ledger_status IN ('CALCULADA','FACTURADA','COBRADA') THEN gym_net_amount_pen WHEN operation_type='MEMBERSHIP_REFUND' AND ledger_status='REEMBOLSADA' THEN -gym_net_amount_pen ELSE 0 END), 0) AS gyms_net_volume_pen " +
                        "FROM commission_ledger c WHERE " + verifiedLedgerSource("c")
        );

        Long pendingRequests = jdbc.queryForObject(
                "SELECT COUNT(*) FROM organization_requests WHERE status IN ('RECIBIDA','EN_REVISION','OBSERVADA')",
                Long.class
        );
        Long totalActiveBranches = jdbc.queryForObject(
                "SELECT COUNT(*) FROM branches WHERE status = 'ACTIVO'",
                Long.class
        );
        Long totalGymsMembershipsGrossCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM payment_records",
                Long.class
        );
        BigDecimal gymsCashCollectedPen = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount_pen), 0) FROM payment_records",
                BigDecimal.class
        );

        BigDecimal platformCommissionsPen = new BigDecimal(String.valueOf(commissionSummary.get("platform_commissions_pen")));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("revenueSeparationNotice",
                "Métricas estrictamente diferenciadas: platformRevenue* pertenece a GYM VIP SaaS; gymsVolume* pertenece a los gimnasios clientes.");
        result.put("platformMrrPen", platformMrrPen);
        result.put("platformCommissionsPen", platformCommissionsPen);
        result.put("platformCollectedCommissionsPen",jdbc.queryForObject(
                "SELECT COALESCE(SUM(e.amount_pen),0) FROM commission_collection_evidence e JOIN commission_ledger c ON c.id=e.ledger_id " +
                "WHERE e.organization_id=c.organization_id AND " + verifiedLedgerSource("c"),BigDecimal.class));
        result.put("historicalUnverifiedCommissionCount",jdbc.queryForObject(
                "SELECT COUNT(*) FROM commission_ledger c WHERE NOT " + verifiedLedgerSource("c"),Long.class));
        result.put("platformTotalEstimatedMonthlyRevenuePen", platformMrrPen.add(platformCommissionsPen));
        result.put("gymsDigitalGrossVolumePen", new BigDecimal(String.valueOf(commissionSummary.get("gyms_gross_volume_pen"))));
        result.put("gymsGatewayFeesPen", new BigDecimal(String.valueOf(commissionSummary.get("gateway_fees_pen"))));
        result.put("gymsDigitalNetVolumePen", new BigDecimal(String.valueOf(commissionSummary.get("gyms_net_volume_pen"))));
        result.put("gymsRecordedPaymentsCount", totalGymsMembershipsGrossCount != null ? totalGymsMembershipsGrossCount : 0L);
        result.put("gymsRecordedPaymentsVolumePen", gymsCashCollectedPen != null ? gymsCashCollectedPen : BigDecimal.ZERO);
        result.put("totalLicensedOrganizations", totalLicensedOrgs);
        result.put("licensesByStatus", licensesByStatus);
        result.put("pendingCompanyRequests", pendingRequests != null ? pendingRequests : 0L);
        result.put("totalActiveBranches", totalActiveBranches != null ? totalActiveBranches : 0L);
        return result;
    }

    public List<Map<String, Object>> listSaasPlans() {
        return jdbc.queryForList(
                "SELECT id, code, name, description, monthly_fee_pen, annual_fee_pen, max_branches, max_users, transaction_commission_pct, included_modules_json, is_active " +
                        "FROM saas_plans ORDER BY monthly_fee_pen ASC"
        ).stream().map(this::camelizeMap).toList();
    }

    public List<Map<String, Object>> listLicenses() {
        return jdbc.queryForList(
                "SELECT l.id, l.organization_id, o.code AS organization_code, o.name AS organization_name, o.status AS organization_status, o.legal_name, o.tax_id, " +
                        "p.code AS plan_code, p.name AS plan_name, p.monthly_fee_pen, l.status, l.started_at, l.expires_at, " +
                        "l.auto_renew, l.max_branches, l.max_users, l.enabled_modules_json, l.allow_data_export, l.notes, l.updated_by, l.updated_at " +
                        "FROM saas_licenses l JOIN organizations o ON o.id = l.organization_id JOIN saas_plans p ON p.id = l.saas_plan_id " +
                        "ORDER BY l.updated_at DESC"
        ).stream().map(this::camelizeMap).toList();
    }

    @Transactional
    public Map<String, Object> upsertLicense(UUID organizationId, String planCode, String status, LocalDate expiresAt,
                                             Integer maxBranches, Integer maxUsers, Boolean autoRenew,
                                             String notes, String actorEmail) {
        String normStatus = normalizeInSet(status, VALID_LICENSE_STATUSES, "Estado de licencia inválido: " + status);
        Map<String, Object> plan = jdbc.queryForMap(
                "SELECT id, max_branches, max_users, included_modules_json FROM saas_plans WHERE UPPER(code) = UPPER(?)",
                planCode
        );
        UUID planId = (UUID) plan.get("id");
        int effBranches = maxBranches != null && maxBranches > 0 ? maxBranches : ((Number) plan.get("max_branches")).intValue();
        int effUsers = maxUsers != null && maxUsers > 0 ? maxUsers : ((Number) plan.get("max_users")).intValue();
        var current=jdbc.queryForList("SELECT max_branches,max_users,auto_renew FROM saas_licenses WHERE organization_id=? FOR UPDATE",organizationId);
        if (!current.isEmpty()) {
            int acceptedBranches=((Number)current.getFirst().get("max_branches")).intValue();
            int acceptedUsers=((Number)current.getFirst().get("max_users")).intValue();
            if (maxBranches!=null && maxBranches!=acceptedBranches || maxUsers!=null && maxUsers!=acceptedUsers) {
                throw new ConflictException("Los límites existentes requieren un reajuste comercial aceptado por la empresa.");
            }
            effBranches=acceptedBranches;
            effUsers=acceptedUsers;
        }
        LocalDate effExpires = SaasLicensePolicy.expiresAt(normStatus, expiresAt, LocalDate.now());
        Boolean currentRenewal = current.isEmpty() ? null : (Boolean) current.getFirst().get("auto_renew");
        boolean effAutoRenew = SaasLicensePolicy.autoRenew(normStatus, autoRenew, currentRenewal);

        jdbc.update(
                "INSERT INTO saas_licenses (id, organization_id, saas_plan_id, status, started_at, expires_at, auto_renew, max_branches, max_users, enabled_modules_json, allow_data_export, notes, updated_by, created_at, updated_at) " +
                        "VALUES (?, ?, ?, ?, CURRENT_DATE, ?, ?, ?, ?, ?, TRUE, ?, ?, NOW(), NOW()) " +
                        "ON CONFLICT (organization_id) DO UPDATE SET " +
                        "saas_plan_id = EXCLUDED.saas_plan_id, status = EXCLUDED.status, expires_at = EXCLUDED.expires_at, " +
                        "auto_renew = EXCLUDED.auto_renew, max_branches = EXCLUDED.max_branches, max_users = EXCLUDED.max_users, " +
                        "allow_data_export = TRUE, notes = EXCLUDED.notes, updated_by = EXCLUDED.updated_by, updated_at = NOW()",
                UUID.randomUUID(), organizationId, planId, normStatus, Date.valueOf(effExpires),
                effAutoRenew, effBranches, effUsers,
                String.valueOf(plan.get("included_modules_json")), notes, actorEmail
        );
        return listLicenses().stream()
                .filter(l -> String.valueOf(organizationId).equals(String.valueOf(l.get("organizationId"))))
                .findFirst()
                .orElseThrow();
    }

    public List<Map<String, Object>> listCommissionRules() {
        return jdbc.queryForList(
                "SELECT id, organization_id, operation_type, commission_type, percentage_rate, fixed_fee_pen, gateway_passthrough_pct, applies_only_settled, is_active, created_by, created_at " +
                        "FROM commission_rules ORDER BY created_at DESC"
        ).stream().map(this::camelizeMap).toList();
    }

    @Transactional
    public Map<String, Object> createCommissionRule(UUID organizationId, String operationType, String commissionType,
                                                    BigDecimal percentageRate, BigDecimal fixedFeePen,
                                                    BigDecimal gatewayPassthroughPct, String actorEmail) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO commission_rules (id, organization_id, operation_type, commission_type, percentage_rate, fixed_fee_pen, gateway_passthrough_pct, applies_only_settled, is_active, created_by) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, TRUE, TRUE, ?)",
                id, organizationId, operationType.trim().toUpperCase(Locale.ROOT),
                commissionType != null ? commissionType.trim().toUpperCase(Locale.ROOT) : "PERCENTAGE",
                percentageRate, fixedFeePen != null ? fixedFeePen : BigDecimal.ZERO,
                gatewayPassthroughPct != null ? gatewayPassthroughPct : new BigDecimal("0.0344"),
                actorEmail
        );
        return camelizeMap(jdbc.queryForMap(
                "SELECT id, organization_id, operation_type, commission_type, percentage_rate, fixed_fee_pen, gateway_passthrough_pct, applies_only_settled, is_active, created_by, created_at FROM commission_rules WHERE id = ?",
                id
        ));
    }

    private String verifiedLedgerSource(String alias) {
        return """
            ((%1$s.operation_type='MEMBERSHIP' AND EXISTS(
                SELECT 1 FROM membership_financials f WHERE f.payment_id=%1$s.source_operation_id
                AND f.organization_id=%1$s.organization_id AND f.status='READY'
                AND f.paid_amount_pen=%1$s.gross_amount_pen AND f.gateway_fee_pen=%1$s.gateway_fee_pen
                AND f.platform_commission_pen=%1$s.platform_commission_pen AND f.gym_net_amount_pen=%1$s.gym_net_amount_pen))
            OR (%1$s.operation_type='MEMBERSHIP_REFUND' AND EXISTS(
                SELECT 1 FROM membership_financial_refunds r JOIN membership_financials f ON f.payment_id=r.payment_id
                WHERE r.id=%1$s.source_operation_id AND f.organization_id=%1$s.organization_id AND f.status='READY'
                AND %1$s.source_reference=f.payment_id::text AND r.amount_pen=%1$s.gross_amount_pen
                AND r.commission_reversal_pen=%1$s.platform_commission_pen AND %1$s.gateway_fee_pen=0
                AND %1$s.gym_net_amount_pen=r.amount_pen-r.commission_reversal_pen)))
            """.formatted(alias);
    }

    public List<Map<String, Object>> listCommissionLedger(UUID organizationId, String status) {
        List<Object> params = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT c.id, c.organization_id, o.name AS organization_name, c.operation_type, c.source_operation_id, c.source_reference, " +
                        "c.payment_status, c.gross_amount_pen, c.gateway_fee_pen, c.platform_commission_pen, c.gym_net_amount_pen, " +
                        "c.ledger_status, c.settled_period, c.notes, c.created_at_utc, c.updated_at_utc, " +
                        "CASE WHEN " + verifiedLedgerSource("c") + " THEN 'VERIFIED_SOURCE' ELSE 'HISTORICAL_PENDING_VERIFICATION' END AS verification_status, " +
                        "CASE WHEN c.operation_type='MEMBERSHIP' AND " + verifiedLedgerSource("c") +
                        " THEN GREATEST(0,c.platform_commission_pen-COALESCE((SELECT SUM(r.commission_reversal_pen) FROM membership_financial_refunds r WHERE r.payment_id=c.source_operation_id),0)" +
                        "-COALESCE((SELECT SUM(e.amount_pen) FROM commission_collection_evidence e WHERE e.ledger_id=c.id),0)) ELSE NULL END AS collectible_amount_pen " +
                        "FROM commission_ledger c JOIN organizations o ON o.id = c.organization_id WHERE 1=1 "
        );
        if (organizationId != null) {
            sql.append("AND c.organization_id = ? ");
            params.add(organizationId);
        }
        if (status != null && !status.isBlank()) {
            sql.append("AND UPPER(c.ledger_status) = UPPER(?) ");
            params.add(status.trim());
        }
        sql.append("ORDER BY c.created_at_utc DESC LIMIT 150");
        return jdbc.queryForList(sql.toString(), params.toArray()).stream().map(this::camelizeMap).toList();
    }

    @Transactional
    public Map<String, Object> recordSettledCommission(UUID organizationId, String operationType, UUID sourceOperationId,
                                                       String sourceReference, String paymentStatus,
                                                       BigDecimal grossAmountPen, String settledPeriod, String notes) {
        throw new ConflictException("El libro se genera únicamente desde operaciones verificadas. Usa el simulador para estimaciones sin registro financiero.");
    }

    @Transactional
    public Map<String, Object> updateCommissionLedgerStatus(UUID id, String newStatus, String notes) {
        String norm = normalizeInSet(newStatus, VALID_LEDGER_STATUSES, "Estado de liquidación inválido: " + newStatus);
        if ("COBRADA".equals(norm)) {
            throw new ConflictException("Registra el cobro con importe, referencia y fecha en el flujo de conciliación.");
        }
        boolean collected=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM commission_collection_evidence WHERE ledger_id=?)",Boolean.class,id));
        if (collected) throw new ConflictException("Una comisión cobrada conserva su evidencia y no admite reetiquetado.");
        boolean verifiedMembership = Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM commission_ledger l JOIN membership_financials f ON f.payment_id=l.source_operation_id
                WHERE l.id=? AND l.operation_type='MEMBERSHIP')
            """,Boolean.class,id));
        if (verifiedMembership && Set.of("ANULADA","REEMBOLSADA").contains(norm)) {
            throw new ConflictException("Registra una devolución verificada para generar su contrapartida.");
        }
        boolean reversal = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM commission_ledger WHERE id=? AND operation_type='MEMBERSHIP_REFUND')",Boolean.class,id));
        if (reversal) throw new ConflictException("Una contrapartida de devolución no admite reetiquetado.");

        jdbc.update(
                "UPDATE commission_ledger SET ledger_status = ?, notes = COALESCE(?, notes), updated_at_utc = NOW() WHERE id = ?",
                norm, notes, id
        );
        return camelizeMap(jdbc.queryForMap(
                "SELECT id, organization_id, operation_type, source_operation_id, source_reference, payment_status, gross_amount_pen, gateway_fee_pen, platform_commission_pen, gym_net_amount_pen, ledger_status, settled_period, notes FROM commission_ledger WHERE id = ?",
                id
        ));
    }

    @Transactional
    public Map<String, Object> submitCompanyRequest(String businessName, String commercialName, String ruc,
                                                    String city, String district, String address,
                                                    String contactName, String contactEmail, String contactPhone,
                                                    int branchesCount, int estimatedMembers, String requestedPlanCode,
                                                    String message, boolean legalAccepted, String legalVersion) {
        if (!legalAccepted) {
            throw new IllegalArgumentException("Debes aceptar explícitamente la Política de Privacidad y Términos de Servicio SaaS.");
        }
        if (ruc == null || !ruc.trim().matches("\\d{11}")) {
            throw new IllegalArgumentException("El RUC debe tener exactamente 11 dígitos numéricos.");
        }
        String tracking = "GYM-" + UUID.randomUUID().toString().replace("-", "").substring(0, 28).toUpperCase(Locale.ROOT);
        UUID id = UUID.randomUUID();
        String normPlan = requestedPlanCode != null && !requestedPlanCode.isBlank()
                ? requestedPlanCode.trim().toUpperCase(Locale.ROOT)
                : "PRO";
        jdbc.update(
                "INSERT INTO organization_requests (id, tracking_code, business_name, commercial_name, ruc, city, district, address, contact_name, contact_email, contact_phone, branches_count, estimated_members, requested_plan_code, message, status, legal_accepted, legal_version) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'RECIBIDA', TRUE, ?)",
                id, tracking, businessName.trim(), commercialName, ruc.trim(), city.trim(), district.trim(),
                address, contactName.trim(), contactEmail.trim().toLowerCase(Locale.ROOT), contactPhone.trim(),
                Math.max(1, branchesCount), Math.max(1, estimatedMembers), normPlan, message,
                legalVersion != null && !legalVersion.isBlank() ? legalVersion : "v2.1-2026-11-29"
        );
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("trackingCode", tracking);
        out.put("status", "RECIBIDA");
        out.put("businessName", businessName.trim());
        out.put("requestedPlanCode", normPlan);
        return out;
    }

    public Optional<Map<String, Object>> trackCompanyRequest(String trackingCode) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT tracking_code, status, created_at_utc, updated_at_utc " +
                        "FROM organization_requests WHERE origin='PUBLIC' AND UPPER(tracking_code) = UPPER(?)",
                trackingCode.trim()
        );
        return rows.stream().findFirst().map(this::camelizeMap);
    }

    public List<Map<String, Object>> listCompanyRequests(String status) {
        String query = """
                SELECT r.*, i.email_status AS invitation_status,o.status AS organization_status,
                    (r.contact_authorized_at IS NOT NULL) AS contact_authorized FROM organization_requests r
                LEFT JOIN organizations o ON o.id=r.approved_organization_id
                LEFT JOIN company_activation_invitations i ON i.request_id = r.id
                """;
        if (status != null && !status.isBlank()) {
            return jdbc.queryForList(query + " WHERE UPPER(r.status) = UPPER(?) ORDER BY r.created_at_utc DESC",
                    status.trim()).stream().map(this::camelizeMap).toList();
        }
        return jdbc.queryForList(query + " ORDER BY r.created_at_utc DESC")
                .stream().map(this::camelizeMap).toList();
    }

    @Transactional
    public Map<String, Object> reviewCompanyRequest(UUID requestId, String status, String notes, String reviewerEmail) {
        String norm = normalizeInSet(status, VALID_REQUEST_STATUSES, "Estado de solicitud inválido: " + status);
        if (!Set.of("EN_REVISION", "OBSERVADA", "RECHAZADA", "ARCHIVADA").contains(norm)) {
            throw new IllegalArgumentException("Utiliza la acción de aprobación para aprovisionar la empresa.");
        }
        int updated = jdbc.update(
                "UPDATE organization_requests SET status = ?, review_notes = ?, reviewed_by = ?, updated_at_utc = NOW() WHERE id = ? AND approved_organization_id IS NULL",
                norm, notes, reviewerEmail, requestId
        );
        if (updated == 0) throw new ConflictException("La solicitud no admite una nueva revisión.");
        return camelizeMap(jdbc.queryForMap("SELECT * FROM organization_requests WHERE id = ?", requestId));
    }

    @Transactional
    @Deprecated
    public Map<String, Object> recordCompanyVerification(UUID requestId, String fiscalStatus, String fiscalCondition,
            String businessName, String representativeEvidence, boolean contactConfirmed, String reviewer) {
        throw new ConflictException("Registra la revisión mediante el flujo de evidencia fiscal atribuida.");
    }

    private boolean canApproveVerifiedCompany(Map<String, Object> request) {
        if (!"ACTIVO".equals(request.get("fiscal_status")) || !"HABIDO".equals(request.get("fiscal_condition"))
                || request.get("verified_contact_at") == null || request.get("fiscal_reviewed_at") == null
                || !Boolean.TRUE.equals(request.get("legal_accepted"))
                || Objects.toString(request.get("representative_evidence"),"").isBlank()
                || Objects.toString(request.get("fiscal_reviewed_by"),"").isBlank()
                || request.get("verified_business_name") == null
                || !com.gymvip.integration.ApiPeruDevRucClient.validRuc(Objects.toString(request.get("ruc"),""))) {
            return false;
        }
        if(!String.valueOf(request.get("business_name")).trim().replaceAll("\\s+", " ")
                .equalsIgnoreCase(String.valueOf(request.get("verified_business_name")).trim().replaceAll("\\s+", " ")))return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM company_fiscal_checks f WHERE f.request_id=? AND f.ruc=? AND f.result_code='FOUND'
                AND f.source IN ('APIPERUDEV','SUNAT_MANUAL') AND f.checked_at>=CURRENT_TIMESTAMP-INTERVAL '24 hours'
                AND f.checked_at<=CURRENT_TIMESTAMP AND f.checked_at=? AND UPPER(f.fiscal_status)='ACTIVO' AND UPPER(f.fiscal_condition)='HABIDO'
                AND UPPER(REGEXP_REPLACE(BTRIM(f.business_name),'[[:space:]]+',' ','g'))=?
                AND (f.source='APIPERUDEV' OR EXISTS(SELECT 1 FROM audit_events a WHERE a.entity_name='CompanyFiscalCheck'
                    AND a.entity_id=f.id::text AND a.action='RECORD_MANUAL_COMPANY_RUC')))
                """,Boolean.class,request.get("id"),request.get("ruc"),request.get("fiscal_reviewed_at"),
                String.valueOf(request.get("verified_business_name")).trim().replaceAll("\\s+"," ").toUpperCase(Locale.ROOT)));
    }

    @Transactional
    public Map<String, Object> approveAndProvisionCompanyRequest(UUID requestId, String reviewerEmail, boolean startTrial) {
        return provision(requestId, reviewerEmail, startTrial, false);
    }

    @Transactional
    public Map<String, Object> provisionAuthorizedRequest(UUID requestId, String reviewerEmail, boolean startTrial) {
        return provision(requestId, reviewerEmail, startTrial, true);
    }

    private Map<String, Object> provision(UUID requestId, String reviewerEmail, boolean startTrial, boolean operatorDecision) {
        Map<String, Object> req = jdbc.queryForList("SELECT * FROM organization_requests WHERE id = ? FOR UPDATE", requestId)
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Solicitud no encontrada."));
        if (req.get("approved_organization_id") != null) {
            return Map.of("requestId", requestId, "organizationId", req.get("approved_organization_id"), "status", req.get("status"));
        }
        if (!Set.of("RECIBIDA", "EN_REVISION", "OBSERVADA").contains(req.get("status"))) {
            throw new ConflictException("La solicitud debe estar en revisión para ser aprobada.");
        }
        if (operatorDecision && req.get("contact_authorized_by") == null) {
            throw new ConflictException("Falta la autorización expresa del contacto.");
        }
        if (!operatorDecision && !canApproveVerifiedCompany(req)) {
            throw new ConflictException("Registra el RUC activo y habido, la razón social coincidente, la representación y el contacto verificado.");
        }
        String contactEmail = String.valueOf(req.get("contact_email")).trim().toLowerCase(Locale.ROOT);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, "onboard-email:" + contactEmail);
        if (accountRepository.existsByEmailIgnoreCase(contactEmail)) {
            if (operatorDecision) throw new com.gymvip.exception.CompanyOnboardingException(
                    org.springframework.http.HttpStatus.CONFLICT, "CONTACT_ACCOUNT_CONFLICT", "El contacto ya pertenece a una cuenta.");
            throw new ConflictException("El correo ya pertenece a una cuenta. Revisa el contacto antes de aprobar.");
        }
        String ruc = String.valueOf(req.get("ruc"));
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, "company-request:" + ruc);
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM organizations WHERE tax_id = ?)", Boolean.class, ruc))) {
            if (operatorDecision) throw new com.gymvip.exception.CompanyOnboardingException(
                    org.springframework.http.HttpStatus.CONFLICT, "COMPANY_ALREADY_EXISTS", "Ya existe una empresa con ese RUC.");
            throw new ConflictException("Ya existe una empresa con ese RUC.");
        }
        String name = req.get("commercial_name") != null && !String.valueOf(req.get("commercial_name")).isBlank()
                ? String.valueOf(req.get("commercial_name"))
                : String.valueOf(req.get("business_name"));
        name = name.trim();
        if (name.length() > 150) throw new IllegalArgumentException("Indica un nombre comercial de hasta 150 caracteres.");
        String slugBase = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        if (slugBase.isBlank()) slugBase = "gym";
        if (slugBase.length() > 50) slugBase = slugBase.substring(0, 50).replaceAll("-$", "");
        String orgCode = slugBase + "-" + UUID.randomUUID().toString().substring(0, 4);
        UUID orgId = UUID.randomUUID();
        String planCode = String.valueOf(req.get("requested_plan_code"));
        if (operatorDecision && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM saas_plans WHERE UPPER(code)=UPPER(?) AND is_active)",Boolean.class,planCode))) {
            throw new IllegalArgumentException("Selecciona un plan empresarial vigente.");
        }

        jdbc.update(
                "INSERT INTO organizations (id, code, name, tax_id, description, plan_tier, status, is_published, legal_name) " +
                        "VALUES (?, ?, ?, ?, ?, ?, 'PENDIENTE_ACTIVACION', FALSE, ?)",
                orgId, orgCode, name, String.valueOf(req.get("ruc")),
                "Gimnasio afiliado a la red GYM VIP (" + req.get("city") + " - " + req.get("district") + ")",
                planCode, req.get("verified_business_name")
        );

        upsertLicense(orgId, planCode, startTrial ? "TRIAL" : "ACTIVA", null,
                null, null, false,
                "Aprovisionamiento automático tras aprobación de solicitud " + req.get("tracking_code"), reviewerEmail);

        jdbc.update(
                "INSERT INTO organization_commercial_profiles (organization_id, slug, headline, tagline, about_text, publish_status, updated_by) " +
                        "VALUES (?, ?, ?, ?, ?, 'BORRADOR', ?)",
                orgId, orgCode, name, "Sede en " + req.get("district") + ", " + req.get("city"),
                "Perfil inicial creado al aprobar solicitud de afiliación.", reviewerEmail
        );

        Account managerAccount = new Account(UUID.randomUUID(), contactEmail,
                passwordEncoder.encode(UUID.randomUUID().toString()),
                Set.of("ADMIN_EMPRESA"), "PENDIENTE_ACTIVACION", false);
        managerAccount.setOrganizationId(orgId);
        accountRepository.saveAndFlush(managerAccount);

        jdbc.update(
                "UPDATE organization_requests SET status = 'APROBADA', approved_organization_id = ?, reviewed_by = ?, contact_authorized_at=COALESCE(contact_authorized_at,NOW()), contact_authorized_by=COALESCE(contact_authorized_by,(SELECT id FROM accounts WHERE LOWER(email)=LOWER(?))), updated_at_utc = NOW() WHERE id = ?",
                orgId, reviewerEmail, reviewerEmail, requestId
        );
        audit.recordEvent(reviewerEmail, "APPROVE_COMPANY_REQUEST", "OrganizationRequest", requestId.toString(), "Empresa aprovisionada");
        return Map.of("requestId", requestId, "status", "APROBADA", "organizationId", orgId, "organizationCode", orgCode);
    }

    public Map<String, Object> exportOrganizationPortableSummary(UUID organizationId, String actorEmail) {
        if(organizationId==null)throw new IllegalArgumentException("Selecciona una empresa para exportar sus datos.");
        Account actor=com.gymvip.security.StaffAccessPolicy.actor(accountRepository,actorEmail);
        if(actor.getRoles().stream().map(com.gymvip.security.PermissionCatalog::canonicalRole)
                .noneMatch(role->Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","AUDITOR_EMPRESA").contains(role)))
            throw com.gymvip.security.StaffAccessPolicy.denied();
        if(tenants==null)throw new IllegalStateException("El contexto empresarial de exportación no está disponible.");
        UUID selected=tenants.effectiveOrganizationId(actor,organizationId);
        Map<String, Object> org = camelizeMap(jdbc.queryForMap(
                "SELECT id, code, name, tax_id, plan_tier, status, is_published, created_at FROM organizations WHERE id = ?",
                selected
        ));
        List<Map<String, Object>> branches = jdbc.queryForList(
                "SELECT id, code, name, city, district, address, status FROM branches WHERE organization_id = ? ORDER BY name ASC",
                selected
        ).stream().map(this::camelizeMap).toList();
        List<Map<String, Object>> ledger = listCommissionLedger(selected, null);

        Map<String, Object> export = new LinkedHashMap<>();
        export.put("exportedAtUtc", LocalDate.now().toString());
        export.put("dataPortabilityGuarantee", "Exportación histórica disponible independientemente del estado comercial de la licencia.");
        export.put("organization", org);
        export.put("branches", branches);
        export.put("commissionLedgerCount", ledger.size());
        export.put("commissionLedger", ledger);
        return export;
    }

    private String normalizeInSet(String value, Set<String> validSet, String message) {
        String norm = value != null ? value.trim().toUpperCase(Locale.ROOT) : "";
        if (!validSet.contains(norm)) {
            throw new IllegalArgumentException(message);
        }
        return norm;
    }

    private Map<String, Object> camelizeMap(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            out.put(toCamelCase(e.getKey()), e.getValue());
        }
        return out;
    }

    private String toCamelCase(String snake) {
        StringBuilder sb = new StringBuilder();
        boolean upperNext = false;
        for (char c : snake.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c == '_') {
                upperNext = true;
            } else if (upperNext) {
                sb.append(Character.toUpperCase(c));
                upperNext = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
