package com.neocat.analysis.infra.trace;

import org.springframework.stereotype.Component;

import com.neocat.analysis.domain.analyzer.Analyzer;
import com.neocat.ingest.domain.tree.MessageTree;
import com.neocat.ingest.domain.validation.FingerprintCalculator;
import com.neocat.trace.domain.tree.RawTreeStore;

/**
 * 与报表独立扇出的原始树归档；失败由 RealtimeConsumer 隔离，不阻塞其他分析域。
 */
@Component
public class TraceArchiveAnalyzer implements Analyzer {

    private final RawTreeStore store;

    private final TraceArchiveMapper mapper;

    private final FingerprintCalculator fingerprints;

    public TraceArchiveAnalyzer(RawTreeStore store, TraceArchiveMapper mapper, FingerprintCalculator fingerprints) {
        this.store = store;
        this.mapper = mapper;
        this.fingerprints = fingerprints;
    }

    @Override
    public String domain() {
        return "trace";
    }

    @Override
    public void analyze(MessageTree tree) {
        store.save(mapper.tree(tree, fingerprints.fingerprint(tree)));
    }
}
