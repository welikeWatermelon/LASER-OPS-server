-- 랭킹 조회 (SGL-04): 주간 랭킹은 created_at 범위로 VALID 기록을 고른다.
-- 사용자 수가 적을 때는 플래너가 전체 스캔을 고르고, 기록이 수십만 건이 되면 이 인덱스로 주간 범위만 읽는다.
create index ranking_runs_valid_created_idx
    on ranking_runs (created_at)
    where status = 'VALID';
