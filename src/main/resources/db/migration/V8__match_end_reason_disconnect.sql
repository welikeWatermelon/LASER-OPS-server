-- 재접속 처리(DUEL-04): 연결이 끊겨 진 판으로 경기가 끝날 수 있다
alter table matches drop constraint matches_end_reason_check;
alter table matches add constraint matches_end_reason_check check (end_reason in ('KO', 'TIME', 'FORFEIT', 'DISCONNECT'));
