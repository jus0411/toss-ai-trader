package com.toss.trading.controller;

import com.fasterxml.jackson.databind.JsonNode;

/** 소수나 큰 수가 조용히 잘리지 않도록 수량은 원본 JSON 값으로 받아 검사합니다. */
public record ManualOrderRequest(String stockCode, String stockName, String orderType, JsonNode quantity) {}
