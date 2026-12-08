package com.gymvip.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.MembershipQuoteRequest;
import com.gymvip.dto.MembershipSaleRequest;
import com.gymvip.dto.MembershipQuoteResponse;
import com.gymvip.dto.MembershipSaleResponse;
import com.gymvip.exception.ConflictException;
import com.gymvip.repository.MembershipRepository;
import com.gymvip.service.MembershipService;
import com.gymvip.service.AuditService;
import com.gymvip.util.MembershipDates;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

@Service
public class MembershipServiceImpl implements MembershipService {
    private static final Set<String> SUPPORTED = Set.of("EFECTIVO", "YAPE", "PLIN", "TRANSFERENCIA", "POS");
    public static final String POLICY = "Días consecutivos según el plan contratado, sin gracia. Inicio incluido y fin excluido en America/Lima. " +
            "Pago completo en caja o mediante enlace Culqi verificado. Renovación vigente desde el fin contratado; vencida desde el día del pago. " +
            "El cambio de plan se aplica al periodo añadido. Constancia interna, no comprobante tributario.";
    private final MembershipRepository repository;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final List<String> methods;
    private record LegacyQuotePlan(UUID id,String name,String benefits,int duration,java.math.BigDecimal price) { }

    public MembershipServiceImpl(MembershipRepository repository, AuditService audit, ObjectMapper json, Clock clock,
            @Value("${MEMBERSHIP_PAYMENT_METHODS:EFECTIVO,YAPE,PLIN,TRANSFERENCIA}") String enabled) {
        this.repository = repository; this.audit = audit; this.json = json; this.clock = clock;
        methods = Arrays.stream(enabled.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> s.toUpperCase(Locale.ROOT)).distinct().toList();
        if (methods.isEmpty() || !SUPPORTED.containsAll(methods)) throw new IllegalArgumentException("Medios de pago inválidos.");
    }
    @Override public List<String> paymentMethods() { return methods; }

    @Override @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public MembershipQuoteResponse quote(MembershipQuoteRequest request) { return buildQuote(request, false); }

    private MembershipQuoteResponse buildQuote(MembershipQuoteRequest request, boolean lock) {
        if (!"ACTIVO".equals(repository.clientStatus(request.clientId(), lock)))
            throw new IllegalArgumentException("El cliente está inactivo.");
        repository.requirePlanOwnership(request.clientId(),request.planId());
        var contract = repository.contract(request.clientId()).orElse(null);
        if (request.operation() == MembershipQuoteRequest.Operation.ENROLL && contract != null && !"CANCELADA".equals(contract.status()))
            throw new ConflictException("El cliente ya tiene contrato. Utilice renovar.");
        if (request.operation() == MembershipQuoteRequest.Operation.RENEW && contract == null)
            throw new ConflictException("El cliente todavía no tiene membresía. Utilice contratar.");
        if (contract != null && !"CANCELADA".equals(contract.status()) && !Set.of("VIGENTE", "VENCIDO", "POR_VENCER").contains(contract.status()))
            throw new ConflictException("No se puede renovar un contrato cancelado o no habilitado.");
        if(contract!=null && "CANCELADA".equals(contract.status()) && request.operation()==MembershipQuoteRequest.Operation.RENEW)
            throw new ConflictException("El contrato está cancelado. Asigna un nuevo plan en lugar de renovarlo.");
        var plan = repository.plan(request.planId(), lock);
        LocalDate today = MembershipDates.today(clock);
        LocalDate previousEnd = contract == null || "CANCELADA".equals(contract.status()) ? null : contract.end();
        LocalDate start = MembershipDates.start(today, previousEnd);
        if(request.operation()==MembershipQuoteRequest.Operation.RENEW && plan.accessTerms().mode()==com.gymvip.model.PlanAccessTerms.Mode.SESSIONS
                && repository.currentSessionsExhausted(request.clientId(),today)) start=today;
        if(request.startDate()!=null) {
            if(request.startDate().isBefore(today)) throw new IllegalArgumentException("La fecha de inicio no puede ser anterior a hoy.");
            if(request.operation()==MembershipQuoteRequest.Operation.RENEW && !request.startDate().equals(start))
                throw new IllegalArgumentException("La renovación respeta la cobertura restante y comienza en la fecha calculada.");
            start=request.startDate();
        }
        LocalDate end = start.plusDays(plan.duration());
        UUID studentVerification = repository.requireAccessEligibility(request.clientId(),plan,start,end,lock);
        UUID membership = contract == null ? null : contract.id();
        var group = request.operation() == MembershipQuoteRequest.Operation.ENROLL && plan.accessTerms().mode()==com.gymvip.model.PlanAccessTerms.Mode.INDIVIDUAL
                ? repository.groupDiscount(request.clientId(),request.planId(),lock) : null;
        var discount = group == null ? java.math.BigDecimal.ZERO
                : plan.price().multiply(group.percentage()).divide(java.math.BigDecimal.valueOf(100),2,java.math.RoundingMode.HALF_UP);
        var finalPrice = plan.price().subtract(discount);
        // Include the local date: a summary cannot silently survive the midnight cutoff.
        boolean individual=plan.accessTerms().mode()==com.gymvip.model.PlanAccessTerms.Mode.INDIVIDUAL;
        String policy = individual ? POLICY : POLICY + " " + plan.accessTerms().description();
        // Keep the individual quote's original shape/policy so this additive rollout does not invalidate an unchanged pending payment link.
        String fingerprint = individual
                ? hash(Arrays.asList(request,membership,new LegacyQuotePlan(plan.id(),plan.name(),plan.benefits(),plan.duration(),plan.price()),previousEnd,today,start,end,POLICY,group))
                : hash(Arrays.asList(request, membership, plan, previousEnd, today, start, end, policy, group, studentVerification));
        return new MembershipQuoteResponse(request.clientId(), request.planId(), membership, plan.id(), plan.name(),
                plan.benefits(), finalPrice, previousEnd, start, end.minusDays(1), end,
                MembershipDates.ZONE.getId(), policy, fingerprint,plan.price(),discount,group==null?null:group.enrollmentId(),plan.accessTerms());
    }

    @Override @Transactional
    public MembershipSaleResponse sell(MembershipSaleRequest request, String key, String actorEmail) {
        return sellInternal(request, key, actorEmail, false);
    }

    @Transactional
    public MembershipSaleResponse sellVerifiedOnline(MembershipSaleRequest request, String key, String actorEmail) {
        if (!"CULQI".equals(request.paymentMethod()) || request.reference() == null || request.reference().isBlank())
            throw new IllegalArgumentException("Se requiere una transacción Culqi verificada.");
        return sellInternal(request, key, actorEmail, true);
    }

    private MembershipSaleResponse sellInternal(MembershipSaleRequest request, String key, String actorEmail, boolean verifiedOnline) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{8,100}"))
            throw new IllegalArgumentException("Idempotency-Key debe contener entre 8 y 100 letras, números, guiones o guiones bajos.");
        String method = request.paymentMethod().trim().toUpperCase(Locale.ROOT);
        String reference = request.reference() == null || request.reference().isBlank() ? null : request.reference().trim();
        var normalized = new MembershipSaleRequest(request.clientId(), request.planId(), request.operation(),
                request.quoteFingerprint(), request.amountPen().setScale(2), method, reference, request.notes(),request.startDate());
        String requestHash = hash(normalized);
        UUID actor = repository.actor(actorEmail);
        repository.lockOperation(actor, key);
        var saved = repository.operation(actor, key);
        if (saved.isPresent()) {
            if (!saved.get().hash().equals(requestHash)) throw new ConflictException("La clave ya se utilizó con otra solicitud.");
            return read(saved.get().response());
        }
        if (!verifiedOnline && repository.hasPendingPaymentLink(request.clientId()))
            throw new ConflictException("Existe un enlace de pago pendiente o en revisión para este cliente. Concilie el cobro antes de registrar otro.");
        if (!verifiedOnline && "CULQI".equals(method))
            throw new IllegalArgumentException("Culqi solo se registra tras verificar el cargo con el proveedor.");
        if (!(verifiedOnline && "CULQI".equals(method)) && !methods.contains(method)) throw new IllegalArgumentException("Medio de pago no habilitado.");
        if (!"EFECTIVO".equals(method) && reference == null)
            throw new IllegalArgumentException("La referencia es obligatoria para pagos no efectivos.");
        var quote = buildQuote(new MembershipQuoteRequest(request.clientId(), request.planId(), request.operation(),request.startDate()), true);
        if (!quote.fingerprint().equals(request.quoteFingerprint()))
            throw new ConflictException("Las fechas o el plan cambiaron. Revise un nuevo resumen antes de cobrar.");
        if (quote.pricePen().compareTo(request.amountPen()) != 0)
            throw new IllegalArgumentException("El cobro debe coincidir con el precio completo autorizado por el backend.");
        UUID contract = quote.membershipId() == null ? UUID.randomUUID() : quote.membershipId();
        if (quote.membershipId() == null) repository.createContract(contract, request.clientId(), quote.planVersionId(), quote.startDate(), quote.endExclusive());
        else repository.extendContract(contract, quote.startDate(), quote.endExclusive());
        UUID payment = UUID.randomUUID();
        var result = new MembershipSaleResponse(contract, UUID.randomUUID(), payment, request.clientId(), quote.planVersionId(),
                quote.planName(), quote.benefits(), quote.policy(), quote.startDate(), quote.lastIncludedDate(), quote.endExclusive(),
                quote.pricePen(), "PEN", method, reference, actorEmail,
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), "VIP-" + payment);
        repository.addPeriod(result.periodId(), contract, quote.planVersionId(), quote.startDate(), quote.endExclusive(), result.paidAtUtc(), quote.policy());
        if (quote.groupEnrollmentId()!=null) repository.redeemGroup(quote.groupEnrollmentId(),request.clientId(),payment);
        repository.addPayment(result, actor);
        repository.paymentNotes(result.paymentId(),request.notes());
        audit.recordEvent(actorEmail, request.operation().name() + "_MEMBERSHIP", "Membership", contract.toString(),
                "Periodo=" + result.periodId() + "; pago=" + payment + "; PEN=" + result.amountPen());
        repository.saveOperation(actor, key, requestHash, write(result));
        return result;
    }
    @Override @Transactional(readOnly = true)
    public List<MembershipSaleResponse> history(UUID client) {
        repository.clientStatus(client, false);
        return repository.history(client);
    }
    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("No se pudo serializar la operación.", ex); }
    }
    private MembershipSaleResponse read(String value) {
        try { return json.readValue(value, MembershipSaleResponse.class); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("No se pudo recuperar la operación.", ex); }
    }
    private String hash(Object value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(write(value).getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
