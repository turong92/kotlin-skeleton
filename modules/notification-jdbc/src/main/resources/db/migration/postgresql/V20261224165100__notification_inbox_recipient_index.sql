-- modules:notification-jdbc — 알림함 목록(NotificationInboxRepository.findByRecipient: 받는 사람으로 거르고 새 이벤트부터)을 위한 색인. 데이터는 옮기지 않는다.
-- 줄이 아주 많은 표에서는 색인 만들기가 표 크기에 비례해 오래 걸리고 그동안 쓰기가 느려지거나 막힐 수 있다 - 한가한 시간에 배포한다
create index if not exists idx_notification_inbox_recipient_created on notification_inbox (recipient_id, event_created_at, event_id);
