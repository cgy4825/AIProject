package com.argus.rag.metrics;

/**
 * Micrometer 指标名常量。
 * <p>
 * 集中管理指标名，供各服务埋点时引用，避免指标名字符串散落各处。
 * 命名规范：{@code argus.<链路>.<指标>}，小写 + 点分隔。
 * </p>
 */
public final class MetricNames {

    private MetricNames() {
    }

    // ── 检索链路 ──

    /** 混合检索总耗时（Timer，标签 evidence_level） */
    public static final String RETRIEVAL_DURATION = "argus.retrieval.duration";
    /** 检索候选数（DistributionSummary，标签 channel=vector/keyword） */
    public static final String RETRIEVAL_CANDIDATES = "argus.retrieval.candidates";
    /** 证据等级分布（Counter，标签 evidence_level=NONE/WEAK/PARTIAL/SUFFICIENT） */
    public static final String RETRIEVAL_EVIDENCE = "argus.retrieval.evidence";

    // ── LLM 链路 ──

    /** LLM 调用耗时（Timer，标签 endpoint=qa/query_planning/hyde） */
    public static final String LLM_DURATION = "argus.llm.duration";
    /** LLM token 消耗（Counter，标签 endpoint + type=prompt/completion/total） */
    public static final String LLM_TOKENS = "argus.llm.tokens";
    /** 查询规划策略分布（Counter，标签 strategy=DIRECT/REWRITE/DECOMPOSE/GLOBAL） */
    public static final String QUERY_PLAN_STRATEGY = "argus.query_plan.strategy";
    /** HyDE 生成失败次数（Counter） */
    public static final String HYDE_FAILURES = "argus.hyde.failures";

    // ── ETL 链路 ──

    /** ETL 处理耗时（Timer，标签 status=success/failed） */
    public static final String ETL_DURATION = "argus.etl.duration";
    /** ETL 生成分块数（DistributionSummary） */
    public static final String ETL_CHUNKS = "argus.etl.chunks";

    // ── 缓存链路 ──

    /** 缓存命中计数（Counter，标签 cache=queryPlan/hyde） */
    public static final String CACHE_HIT = "argus.cache.hit";
    /** 缓存未命中计数（Counter，标签 cache=queryPlan/hyde） */
    public static final String CACHE_MISS = "argus.cache.miss";
}
