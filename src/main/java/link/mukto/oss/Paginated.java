package link.mukto.oss;

import java.util.List;

public record Paginated<T>(
        List<T> data,
        int page,
        int size,
        long totalElements,
        int totalPages
) {
    public Paginated(List<T> data, int page, int size, long totalElements) {
        this(
                data,
                page,
                size,
                totalElements,
                (int) Math.ceil((double) totalElements / size)
        );
    }
}
