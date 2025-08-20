package link.mukto.oss;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.*;

import java.lang.reflect.Field;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class JpaQueryFilter {
    private static final Pattern QUERY_PATTERN = Pattern.compile("([a-zA-Z0-9_]+)(=|!=|>=|<=|>|<|~|\\()?([^)]*)");

    /**
     * Finds entities by applying the provided filters.
     *
     * @param em         EntityManager instance
     * @param entityClass Class of the entity to query
     * @param queryString Query string containing filters, pagination, and sorting
     * @param <T>        Type of the entity
     * @return Paginated result containing the filtered entities
     */
    public static <T> Paginated<T> find(EntityManager em, Class<T> entityClass, String queryString) {
        Filter filter = getFilter(queryString);
        CriteriaBuilder cb = em.getCriteriaBuilder();

        // ---------- Data Query ----------
        CriteriaQuery<T> cq = cb.createQuery(entityClass);
        Root<T> root = cq.from(entityClass);
        Predicate[] dataPredicates = buildPredicates(cb, root, entityClass, filter.getConditions());
        cq.where(cb.and(dataPredicates));

        // ---------- Count Query ----------
        CriteriaQuery<Long> countQuery = cb.createQuery(Long.class);
        Root<T> countRoot = countQuery.from(entityClass);
        Predicate[] countPredicates = buildPredicates(cb, countRoot, entityClass, filter.getConditions());
        countQuery.select(cb.count(countRoot)).where(cb.and(countPredicates));

        // ----------- Execute Count Query ----------
        long totalElements = em.createQuery(countQuery).getSingleResult();

        // ---------- Execute Data Query ----------
        TypedQuery<T> query = em.createQuery(cq);
        query.setFirstResult(filter.getPage() * filter.getPageSize());
        query.setMaxResults(filter.getPageSize());
        List<T> content = query.getResultList();

        // ---------- Wrap Result ----------
        return new Paginated<>(content, filter.getPage(), filter.getPageSize(), totalElements);
    }

    /**
     * Parses the query string and extracts filters, pagination, and sorting information.
     *
     * @param queryString The query string to parse. Example: "page=1&pageSize=10&orderBy=name&orderDirection=asc&filter=name~Jobair"
     * @return Filter object containing parsed information
     */
    private static Filter getFilter(String queryString) {
        Filter filter = new Filter();
        if (queryString == null || queryString.isEmpty()) {
            return filter;
        }

        String decodedQueryString = URLDecoder.decode(queryString, StandardCharsets.UTF_8);
        String[] params = decodedQueryString.split("&");
        for (String param : params) {
            String[] keyValue = param.split("=", 2); // limit=2 ensures values with '=' are preserved
            if (keyValue.length != 2) continue;

            String key = keyValue[0];
            String value = keyValue[1];

            switch (key) {
                case "page":
                    filter.setPage(Integer.parseInt(value));
                    break;
                case "pageSize":
                    filter.setPageSize(Integer.parseInt(value));
                    break;
                case "orderBy":
                    filter.setOrderBy(value);
                    break;
                case "orderDirection":
                    filter.setOrderDirection(value);
                    break;
                case "filter":
                    Condition filterCondition = getCondition(value);
                    if (filterCondition != null) {
                        filter.getConditions().add(filterCondition);
                    }
                    break;
                default:
                    break;
            }
        }

        return filter;
    }


    /**
     * Parses a filter part of the query string to create a Condition object.
     *
     * @param filterPart The filter part of the query string
     * @return Condition object representing the filter
     */
    private static Condition getCondition(String filterPart) {
        Matcher matcher = QUERY_PATTERN.matcher(filterPart);
        if (matcher.find()) {
            String field = matcher.group(1);
            String operator = matcher.group(2);
            String value = matcher.group(3);
            return new Condition(field, operator, value);
        }
        return null;
    }

    /**
     * Builds a list of predicates based on the provided filters.
     *
     * @param cb          CriteriaBuilder instance
     * @param root        Root of the entity
     * @param entityClass Class of the entity
     * @param filters     List of conditions to apply
     * @param <T>         Type of the entity
     * @return Array of predicates
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static <T> Predicate[] buildPredicates(CriteriaBuilder cb, Root<T> root, Class<T> entityClass, List<Condition> filters) {
        List<Predicate> predicates = new ArrayList<>();

        for (Condition filter : filters) {
            String fieldName = getEntityFieldName(entityClass, filter.field());
            Path<?> path = root.get(fieldName);

            switch (filter.operator()) {
                case "=":
                    predicates.add(cb.equal(path, filter.value()));
                    break;

                case "~":
                    predicates.add(cb.like(cb.lower(path.as(String.class)),  filter.value().toString().toLowerCase()));
                    break;

                case ">", "<", ">=", "<=": {
                    if (!(filter.value() instanceof Comparable compValue)) {
                        throw new IllegalArgumentException("Value must be Comparable for operator " + filter.operator());
                    }

                    Path<Comparable> compPath = (Path<Comparable>) path;
                    switch (filter.operator()) {
                        case ">"  -> predicates.add(cb.greaterThan(compPath, compValue));
                        case "<"  -> predicates.add(cb.lessThan(compPath, compValue));
                        case ">=" -> predicates.add(cb.greaterThanOrEqualTo(compPath, compValue));
                        case "<=" -> predicates.add(cb.lessThanOrEqualTo(compPath, compValue));
                    }
                    break;
                }

                case "(":
                    String[] values = filter.value().toString().split(",");
                    CriteriaBuilder.In<Object> inClause = cb.in(path);
                    for (String value : values) {
                        inClause.value(value.trim());
                    }
                    predicates.add(inClause);
                    break;

                default:
                    throw new IllegalArgumentException("Unsupported operator: " + filter.operator());
            }
        }

        return predicates.toArray(new Predicate[0]);
    }

    /**
     * Retrieves the field name from the entity class based on the provided field name.
     * It checks for @JsonProperty annotations and falls back to direct field names.
     *
     * @param entityClass The class of the entity
     * @param fieldName   The field name to look for
     * @return The actual field name in the entity class
     */
    public static String getEntityFieldName(Class<?> entityClass, String fieldName) {
        for (Field field : entityClass.getDeclaredFields()) {
            if(field.isAnnotationPresent(QueryField.class)) {
                field.setAccessible(true);
                QueryField property = field.getAnnotation(QueryField.class);
                if (property != null && property.value().equals(fieldName)) {
                    return field.getName();
                }
            }
            // Fallback: direct match with field name
            if (field.getName().equals(fieldName)) {
                return field.getName();
            }
        }

        // If not found in declared fields, also check superclass fields (for inheritance cases)
        Class<?> superClass = entityClass.getSuperclass();
        if (superClass != null && superClass != Object.class) {
            return getEntityFieldName(superClass, fieldName);
        }

        throw new IllegalArgumentException(String.format("Field '%s' is not found in class %s", fieldName, entityClass.getName()));
    }

}
