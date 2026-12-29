package com.toss.trading.controller;

/** 봇 등록·수정 요청. id와 상태 메시지는 클라이언트가 정할 수 없으므로 받지 않습니다. */
public record BotRequest(String stockCode, String stockName, String algorithmType, String parameters,
                         Double stopLossPercent, Double takeProfitPercent, boolean active) {}
