# 작업 기록: 모의 매매 버그 수정과 보안 강화 (2026-12-29)

- 기준 커밋: `3c2cb92` (main)
- 브랜치: `fix/mock-trading-and-security`
- 아래 커밋 메시지와 PR 본문은 그대로 옮겨 쓸 수 있습니다.

## 1. 진행 순서

1. 레포 분석: 코드와 토스 공식 OpenAPI 스펙(1.2.32) 대조
2. 모의 모드로 빌드·실행 (JDK 18, Maven 3.9.16)
3. 매매 버그 수정, 난수 데이터 제거, 실전 모드 차단
4. 화면에서 모의 봇을 등록해 자동 매수 시연
5. 보안 점검 후 발견 사항 수정, 라이브러리 업그레이드
6. 테스트와 실행 중인 서버로 재확인

## 2. 매매 버그

| 문제 | 원인 | 수정 | 주요 파일 |
|---|---|---|---|
| 매수하면 총자산이 줄고 킬스위치가 오작동 | 매수 시 현금만 빼고 주식 평가액을 더하지 않음. 킬스위치가 재평가보다 먼저 실행됨 | 평가액 반영, 재평가 후 판단, 실제 전일 기록과 비교 | `MockTossOrderService`, `AssetValuationService`(신규), `AccountKillSwitchService` |
| 킬스위치가 일부 종목만 청산하고, 재가동하면 다시 발동 | 활성 봇 종목만 매도, 손실 기준점이 초기화되지 않음 | 모든 보유 종목 청산, `risk_baseline` 기록 | `AccountKillSwitchService`, `AssetHistory` |
| 손절 매도가 실행되지 않음 | 서킷브레이커가 먼저 봇을 끄고 건너뜀 | 손절을 먼저 실행하고 봇 정지 | `TradingScheduler`, `CircuitBreakerService` |
| 리밸런싱이 종목 전량을 매도 | 매도 수량을 전달하지 않음 | 수량 지정 매도 추가 | `TossOrderService`, `TradingScheduler` |
| 다른 회사나 오래된 기사로 매수 | 제목의 키워드만 확인 | 종목명·24시간 이내·당일 매수 여부 확인 | `EventDrivenTradingService` |
| 감시 중에 끈 봇이 다시 켜질 수 있음 | 엔티티 전체를 저장해 덮어씀 | 활성 봇의 상태 메시지만 갱신 | `TradingBotRepository` |
| `database is locked` 오류 | 읽기 후 쓰기로 바뀌는 트랜잭션 충돌 | IMMEDIATE 트랜잭션, WAL, 대기 시간 | `application.yml` |
| 일일 리포트 조회 오류 | 하루 여러 기록을 단건으로 조회 | 최신 기록 조회 | `CombinedNotificationService` |
| 투자 일지가 장중에 0건으로 확정 | 첫 화면 조회 때 하루치를 저장 | 16시 이후 생성 | `DashboardController`, `TradingScheduler` |
| `018260` 종목명 오류 | 대한전선으로 등록됨 | 삼성SDS로 수정 | `DashboardController` |

## 3. 난수·가짜 데이터 제거

- 과거 일봉, 거래량, 인기 종목, 전략 아레나, 백테스트를 네이버의 실제 시세로 교체. 시세가 없으면 임의 가격으로 체결하지 않음
- 백테스트: 실시간 봇과 같은 조건식, 정수 주, 수수료 0.015%·거래세 0.20%(가정값) 반영, 손실 매도를 승리로 세지 않음. 손절·익절 설정은 반영하지 않음
- AI 키가 없거나 호출에 실패하면 규칙 기반 참고값으로 표시하고 AI 의견이 아님을 명시
- 종료된 모델 교체: Gemini `gemini-3.8-flash`, Groq `openai/gpt-oss-120b` (환경변수로 변경 가능)

## 4. 보안

| 문제 | 수정 | 주요 파일 |
|---|---|---|
| 외부 사이트가 DNS 리바인딩이나 교차 사이트 요청으로 API 호출 | Host, Origin, Sec-Fetch-Site, 프록시 헤더 검사 | `LocalAccessFilter` |
| 로그인이 없는데 웹훅용으로 포트를 열어야 함 | 웹훅 삭제, 5초 간격 폴링으로 교체. 루프백이 아닌 주소로는 시작 거부 | `TelegramPollingService`, `StartupGuard` |
| 지연 초기화 옵션으로 실전 모드 차단 우회 | 빈 생성 전에 검사. 실전 주문·계좌 코드 삭제 | `StartupGuard` |
| 입력 검증 없음, 엔티티 직접 바인딩 | 요청 DTO와 허용 목록·범위 검사, 종목명은 서버가 결정 | `RequestValidator`, `BotRequest`, `ManualOrderRequest` |
| 긴 숫자로 CPU 점유(CVE-2026-89407) | Jackson 업그레이드, 본문 64KB 제한 | `pom.xml`, `LocalAccessFilter` |
| 텔레그램 토큰이 오류 로그에 남음 | 상태 코드와 예외 종류만 기록 | `SafeText` |
| 이메일·텔레그램 HTML 주입 | 외부 값 이스케이프 | `SafeText` 사용처 |
| 뉴스 제목만으로 자동 매수 | 기본값을 알림으로 변경(`NEWS_AUTO_BUY=false`) | `EventDrivenTradingService` |
| AI 응답과 뉴스 제목을 그대로 신뢰 | 허용 항목·범위로 정리, 프롬프트에 데이터임을 명시 | `AiResponseSanitizer` |
| 외부에서 AI 호출량 소모 | POST로 변경, 10분 캐시, 분당 15회 제한 | `AiUsageGuard` |
| 메일 암호화가 선택 사항, 시간 제한 없음 | STARTTLS 필수, 10초 제한, 스케줄러 스레드 분리 | `application.yml` |
| Vite 편집기 실행 주소 노출 | Vite 업그레이드, 해당 주소 차단 | `vite.config.js` |

### 라이브러리

| 구성 요소 | 이전 | 이후 |
|---|---|---|
| Spring Boot | 3.3.4 | 3.5.16 |
| Jackson / Tomcat | 2.17.2 / 10.1.30 | 2.21.10 / 10.1.63 |
| Netty / Logback / Log4j API | 4.1.113 / 1.5.8 / 2.23.1 | 4.1.142 / 1.5.38 / 2.25.5 |
| sqlite-jdbc / Hibernate | 3.46.0.0 / 6.5.3 | 3.49.1.0 / 6.6.53 |
| Vite / axios / recharts | 8.1.3 / 1.18.1 / 3.9.2 | 8.4.6 / 1.23.0 / 3.11.3 |

## 5. 동작이 바뀐 점

- `TRADING_MODE=real`이거나 `server.address`가 이 PC가 아니면 서버가 시작되지 않음
- 텔레그램 웹훅(`/api/telegram/webhook`) 삭제. 이전에 등록했다면 `deleteWebhook` 필요. 2분 넘게 지난 명령은 무시
- `ai-analysis`, `ai-committee`, `sentiment` API가 GET에서 POST로 변경
- 손절을 설정하지 않은 봇은 평단가 대비 -5%에서 매도 없이 정지 (원래 있었으나 오류로 동작하지 않던 기능)
- 보유 수량보다 많은 매도는 거부 (이전에는 전량 매도)
- `OPENAI_API_KEY` 설정 삭제 (사용하는 코드가 없었음)
- DB에 `asset_history.risk_baseline` 열이 자동 추가됨

## 6. 검증

- 자동 테스트 38개 통과: 매매 13, 보안 19, 백테스트 4, AI 응답 2
- 실행 중인 서버: 리바인딩·교차 사이트·프록시 요청 403, 삭제된 웹훅 404, 잘못된 봇 설정·수량 400
- `--trading.mode=real --spring.main.lazy-initialization=true`로도 시작되지 않음
- 화면: 카카오 적립식 봇(10분, 1주)이 자동 매수, 주문 내역과 자산에 반영
- `npm audit` 0건

테스트 실행 (JDK 21이면 `-Djava.version=18` 생략):

```
cd backend
mvn test -Djava.version=18
```

## 7. 남은 일과 확인하지 못한 것

- **Spring Framework 6.2.19에 권고 8종, Spring Boot 3.5.16에 1종, reactor-core 3.7.19에 2종이 남음.** Spring Framework 수정은 7.0.9, reactor-core는 3.8.7에만 있어 Spring Boot 4 이전이 필요. 권고 제목을 기준으로 이 앱이 쓰지 않는 기능(SSE, WebSocket, XsltView, 함수형 엔드포인트 등)으로 판단했으며 권고 전문을 모두 검토하지는 않음
- 실제 키가 필요한 토스·Gemini·Groq·텔레그램·Gmail 연동은 시험하지 않음. 텔레그램 폴링은 가짜 서버로만 확인
- 브라우저를 이용한 실제 DNS 리바인딩 공격은 재현하지 않음 (헤더 위조로 확인)
- 로그인 기능은 없음. 같은 PC의 다른 프로그램은 API를 호출할 수 있음
- JDK 21에서는 빌드해 보지 않음. `run.bat`에는 원 제작자 PC의 경로가 고정되어 있음
- 장중 최고 평가액은 별도로 저장하지 않아, 최대 낙폭은 자산 기록 단위로 계산됨

## 8. 커밋 구성

`TradingScheduler`, `DashboardController` 등에 매매 수정과 보안 수정이 섞여 있어 백엔드는 한 커밋으로 묶었습니다.
서버와 화면은 함께 배포해야 합니다(API가 POST로 변경됨).

1. `backend/`, `.env.example`

   ```
   fix: 모의 매매 오류 수정, 실전 모드 차단, 보안 강화

   - 매수 시 총자산 감소, 킬스위치 오작동, 손절 미실행, 리밸런싱 전량 매도 수정
   - 난수 시세와 가짜 AI 의견을 실제 시세와 규칙 기반 참고값으로 교체
   - 로컬 접근 필터, 입력 검증, HTML 이스케이프, 토큰 로그 제거
   - 텔레그램 웹훅을 폴링으로 교체, 실전 주문 코드 삭제
   - Spring Boot 3.5.16 및 보안 수정 라이브러리 적용
   - 재발 방지 테스트 38개 추가
   ```

2. `frontend/`

   ```
   fix: 실제 시세·손익 표시와 API 변경 반영, Vite 8.4.6 적용
   ```

3. `README.md`, `docs/`

   ```
   docs: 모의 전용 정책, 보안 구조, 작업 기록 추가
   ```

## 9. PR 본문 초안

제목: `모의 매매 오류 수정 및 보안 강화`

```
## 요약
모의 매매가 자산과 손실을 잘못 계산하던 문제를 고치고, 검증되지 않은 실전 모드를 막았습니다.
난수로 만들던 시세와 AI 의견을 제거하고, 로컬 API의 보안 문제를 수정했습니다.

## 주요 변경
- 총자산, 킬스위치, 손절, 리밸런싱, 뉴스 매수 로직 수정
- 차트·순위·백테스트에 실제 일봉 사용
- 외부 사이트·프록시 요청 차단, 입력 검증, 메시지 이스케이프
- 텔레그램 웹훅을 폴링으로 교체
- Spring Boot 3.5.16, Vite 8.4.6 등 업그레이드

## 호환성
- TRADING_MODE=real로는 시작되지 않습니다.
- AI 분석 API 3개가 POST로 바뀌었습니다.
- 텔레그램 웹훅을 등록했다면 deleteWebhook이 필요합니다.
- 뉴스 자동 매수는 기본으로 꺼져 있습니다(NEWS_AUTO_BUY).

## 테스트
- mvn test: 38개 통과
- npm run build 성공, npm audit 0건
- 실행 중인 서버에서 차단 동작과 봇 자동 매수 확인

## 남은 일
- 남은 Spring 권고를 해결하려면 Spring Boot 4 이전이 필요합니다.
- 토스·텔레그램·Gmail·AI의 실제 연동은 시험하지 않았습니다.
```
