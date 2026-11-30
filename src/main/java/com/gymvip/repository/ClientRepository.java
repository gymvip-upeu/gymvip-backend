package com.gymvip.repository;

import com.gymvip.entity.Client;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface ClientRepository extends JpaRepository<Client, UUID> {

    boolean existsByMemberCode(String memberCode);

    Optional<Client> findByMemberCode(String memberCode);

    String COMPANY_SCOPE = "c.branchId IN (SELECT b.id FROM BranchEntity b WHERE b.organizationId=:org AND (cast(:branch as uuid) IS NULL OR b.id=:branch))";

    @Query("SELECT c FROM Client c WHERE c.id=:id AND " + COMPANY_SCOPE)
    Optional<Client> findByIdInCompany(@Param("id") UUID id, @Param("org") UUID organizationId, @Param("branch") UUID branchId);

    @Query("SELECT c FROM Client c WHERE c.memberCode=:code AND " + COMPANY_SCOPE)
    Optional<Client> findByMemberCodeInCompany(@Param("code") String memberCode, @Param("org") UUID organizationId, @Param("branch") UUID branchId);

    @Query("SELECT DISTINCT c FROM Client c LEFT JOIN c.documents d WHERE " +
           "(:query IS NULL OR :query = '' OR " +
           "LOWER(c.firstName) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.lastName) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(CONCAT(c.firstName, ' ', c.lastName)) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.email) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.phone) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.memberCode) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(d.documentNumber) LIKE LOWER(CONCAT('%', :query, '%')))")
    Page<Client> searchClients(@Param("query") String query, Pageable pageable);

    @Query("SELECT DISTINCT c FROM Client c LEFT JOIN c.documents d WHERE " + COMPANY_SCOPE + " AND " +
           "(:query IS NULL OR :query = '' OR " +
           "LOWER(c.firstName) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.lastName) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(CONCAT(c.firstName, ' ', c.lastName)) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.email) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.phone) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(c.memberCode) LIKE LOWER(CONCAT('%', :query, '%')) OR " +
           "LOWER(d.documentNumber) LIKE LOWER(CONCAT('%', :query, '%')))")
    Page<Client> searchInCompany(@Param("query") String query, @Param("org") UUID organizationId,
                                 @Param("branch") UUID branchId, Pageable pageable);
}
