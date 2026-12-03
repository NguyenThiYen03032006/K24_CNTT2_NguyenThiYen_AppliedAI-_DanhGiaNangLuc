package vn.rikkei.jobmatch.application;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ApplicationRepository extends JpaRepository<JobApplication, Long> {

    boolean existsByJobIdAndCandidateEmailIgnoreCase(Long jobId, String candidateEmail);

    List<JobApplication> findByJobIdOrderByAppliedAtAscIdAsc(Long jobId);

    @Query("select a from JobApplication a join fetch a.job j where a.id = :id")
    Optional<JobApplication> findByIdWithJob(@Param("id") Long id);

    @Query("select a from JobApplication a join fetch a.job j "
            + "where j.id = :jobId and (:status is null or a.status = :status) "
            + "order by a.appliedAt asc, a.id asc")
    List<JobApplication> findByJobIdAndOptionalStatus(@Param("jobId") Long jobId, @Param("status") String status);
}
