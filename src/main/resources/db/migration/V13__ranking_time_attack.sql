-- 랭킹 모드를 무한 웨이브에서 60초 타임어택으로 바꾼다 (SGL-03, 2026-12-22 결정).
-- 출시 전이라 무한 웨이브 기록은 지운다. 순위 기준이 달라 섞어 보여줄 수 없다
delete from ranking_runs;

alter table ranking_runs
    drop column best_wave,
    drop column play_ms,
    drop column wave_durations_ms,
    add column hits        integer not null check (hits >= 0),
    -- 처치 목록 [{atMs, enemyCode}]. 점수를 다시 계산하고 규칙이 바뀌면 다시 검사하려고 남긴다
    add column kill_events jsonb   not null check (jsonb_typeof(kill_events) = 'array');

-- 사용자마다 최고 점수를 고르는 조회 (RankingBoardRepository)
create index ranking_runs_valid_user_score_idx
    on ranking_runs (user_id, score desc, created_at, id)
    where status = 'VALID';
