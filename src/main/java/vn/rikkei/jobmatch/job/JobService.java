package vn.rikkei.jobmatch.job;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.jobmatch.common.BadRequestException;
import vn.rikkei.jobmatch.common.PageResponse;
import vn.rikkei.jobmatch.common.ResourceNotFoundException;

@Service
@Transactional(readOnly = true)
public class JobService {

    private static final List<String> ORDERED_LEVELS = List.of("INTERN", "FRESHER", "JUNIOR", "MIDDLE");

    private final JobRepository jobRepository;

    public JobService(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    public PageResponse<JobResponse> search(String level, String skill, int page, int size) {
        if (page < 0 || size < 1 || size > 50) {
            throw new BadRequestException("page phải >= 0, size từ 1 đến 50");
        }
        String lv = level == null || level.isBlank() ? null : level.trim().toUpperCase();
        String sk = skill == null || skill.isBlank() ? null : skill.trim();
        PageRequest p = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "postedAt", "id"));
        return PageResponse.from(jobRepository.search(lv, sk, p).map(JobResponse::from));
    }

    public JobResponse getById(Long id) {
        return jobRepository.findById(id).map(JobResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tin tuyển dụng id=" + id));
    }

    public JobStatsResponse getStats() {
        Map<String, Long> openJobsByLevel = toLevelCountMap(jobRepository.countOpenJobsByLevel());
        Map<String, Long> applicationsByLevel = toLevelCountMap(jobRepository.countApplicationsByJobLevel());

        List<JobStatsResponse.LevelStats> byLevel = ORDERED_LEVELS.stream()
                .map(level -> new JobStatsResponse.LevelStats(
                        level,
                        openJobsByLevel.getOrDefault(level, 0L),
                        applicationsByLevel.getOrDefault(level, 0L)
                ))
                .toList();
        return new JobStatsResponse(byLevel);
    }

    private Map<String, Long> toLevelCountMap(List<JobRepository.LevelCount> counts) {
        Map<String, Long> map = new HashMap<>();
        for (JobRepository.LevelCount lc : counts) {
            if (lc.getLevel() != null) {
                map.merge(lc.getLevel().trim().toUpperCase(), lc.getCount(), Long::sum);
            }
        }
        return map;
    }
}
