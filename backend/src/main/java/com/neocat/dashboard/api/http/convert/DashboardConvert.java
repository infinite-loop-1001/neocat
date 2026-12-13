package com.neocat.dashboard.api.http.convert;

import com.google.common.collect.Lists;
import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.exception.ValidationException;
import com.neocat.dashboard.domain.card.*;
import com.neocat.dashboard.domain.dashboard.Dashboard;
import com.neocat.dashboard.domain.formula.FormulaParser;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.ListUtils;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;
import org.mapstruct.IterableMapping;
import org.mapstruct.NullValueMappingStrategy;

import java.math.BigDecimal;

import com.neocat.dashboard.api.http.dto.card.CardDraft;
import com.neocat.dashboard.api.http.dto.card.CardResponse;
import com.neocat.dashboard.api.http.dto.dashboard.DashboardResponse;
import com.neocat.dashboard.api.http.dto.series.Gap;
import com.neocat.dashboard.api.http.dto.series.SeriesPoint;
import com.neocat.dashboard.api.http.dto.series.SeriesResponse;
import com.neocat.dashboard.api.http.dto.card.TargetResponse;
import com.neocat.dashboard.api.http.dto.card.Threshold;
import com.neocat.dashboard.api.http.dto.series.Undefined;
import com.neocat.dashboard.api.http.convert.series.SeriesModel;

@Mapper(componentModel = "spring")
public interface DashboardConvert {

    DashboardResponse dashboard(Dashboard dashboard);

    default Card card(CardDraft draft, long dashboardId) {
        return new Card(0, dashboardId, draft.getService(), draft.getTargetKind(), draft.getTargetType(),
                draft.getTargetName(), draft.getMetricLabels(), Lists.newArrayList(), draft.getFormula(),
                Objects.isNull(draft.getTimeRange()) ? "RECENT_24H" : draft.getTimeRange(), 0,
                toThresholdLines(draft.getThresholdLines()));
    }

    default List<ThresholdLine> toThresholdLines(List<Threshold> lines) {
        if (CollectionUtils.isEmpty(lines)) {
            return Lists.newArrayList();
        }
        return lines.stream().map(this::toThresholdLine).toList();
    }

    default ThresholdLine toThresholdLine(Threshold line) {
        if (Objects.isNull(line) || Objects.isNull(line.getDirection()) || line.getDirection().isBlank()
                || Objects.isNull(line.getValue())) {
            throw new ValidationException(ErrorCode.INVALID_PARAM, "阈值线方向与数值不能为空");
        }
        try {
            return new ThresholdLine(
                    ThresholdDirection.valueOf(line.getDirection().trim().toUpperCase(Locale.ROOT)),
                    line.getValue());
        } catch (IllegalArgumentException e) {
            throw new ValidationException(ErrorCode.INVALID_PARAM, "不支持的阈值线方向：" + line.getDirection());
        }
    }

    @Mapping(target = "unit", expression = "java(formulaUnit(card))")
    CardResponse card(Card card);

    TargetResponse target(AlertableTarget target);

    Threshold threshold(ThresholdLine line);

    @IterableMapping(nullValueMappingStrategy = NullValueMappingStrategy.RETURN_DEFAULT)
    List<Threshold> thresholds(List<ThresholdLine> lines);

    default String formulaUnit(Card card) {
        var parsed = new FormulaParser().parse(card.getFormula());
        return parsed.valid() ? parsed.getFormula().unit().name() : "NUMBER";
    }

    /**
     * 现有卡片应用服务的读模型只在此边界转换，不让 Map 穿过 HTTP 出口。
     */
    @SuppressWarnings("unchecked")
    default SeriesResponse series(Map<String, Object> model) {
        List<Map<String, Object>> points = (List<Map<String, Object>>) model.get("points");
        List<Map<String, Object>> gaps = (List<Map<String, Object>>) model.get("gaps");
        List<Map<String, Object>> undefined = (List<Map<String, Object>>) model.get("isUndefined");
        return series(new SeriesModel(((Number) model.get("cardId")).longValue(), (String) model.get("formula"),
                (String) model.get("unit"), ListUtils.emptyIfNull((List<ThresholdLine>) model.get("thresholdLines")),
                points, gaps, undefined));
    }

    SeriesResponse series(SeriesModel model);

    @Mapping(target = "bucketStart", source = "bucketStart", qualifiedByName = "mapNumber")
    @Mapping(target = "bucketEnd", source = "bucketEnd", qualifiedByName = "mapNumber")
    @Mapping(target = "value", source = "value", qualifiedByName = "mapDecimal")
    @Mapping(target = "outcome", source = "outcome", qualifiedByName = "mapText")
    SeriesPoint point(Map<String, Object> point);

    @Mapping(target = "bucketStart", source = "bucketStart", qualifiedByName = "mapNumber")
    @Mapping(target = "missingInputs", source = "missingInputs", qualifiedByName = "mapMissingInputs")
    Gap gap(Map<String, Object> gap);

    @Mapping(target = "bucketStart", source = "bucketStart", qualifiedByName = "mapNumber")
    @Mapping(target = "reason", source = "reason", qualifiedByName = "mapText")
    Undefined undefined(Map<String, Object> undefined);

    @Named("mapNumber")
    default long number(Object value) {
        return ((Number) value).longValue();
    }

    @Named("mapText")
    default String text(Object value) {
        return (String) value;
    }

    @Named("mapDecimal")
    default BigDecimal decimal(Object value) {
        return (BigDecimal) value;
    }

    @SuppressWarnings("unchecked")
    @Named("mapMissingInputs")
    default List<String> missingInputs(Object value) {
        return (List<String>) value;
    }

}
