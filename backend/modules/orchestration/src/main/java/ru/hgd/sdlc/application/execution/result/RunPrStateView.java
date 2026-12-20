package ru.hgd.sdlc.application.execution.result;

/**
 * Наблюдаемое состояние одного PR из репо-строки рана: источник — SCM-хост
 * ({@code ScmPrService.fetchPrState}), а не локальное поле рана.
 *
 * @param alias         алиас репозитория в ране (repо-строка)
 * @param prUrl         URL PR в SCM-хосте
 * @param prNumber      номер PR в SCM-хосте
 * @param merged        смёрджен ли PR (null, если состояние недоступно)
 * @param closed        закрыт ли PR без мёрджа (null, если состояние недоступно)
 * @param mergeCommitSha SHA мёрдж-коммита, если PR смёрджен
 * @param unavailable   true, если состояние не удалось получить (сбой SCM-вызова/токена)
 */
public record RunPrStateView(
        String alias,
        String prUrl,
        Integer prNumber,
        Boolean merged,
        Boolean closed,
        String mergeCommitSha,
        boolean unavailable
) {
}
