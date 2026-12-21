-- 랭킹 조회 (SGL-04): VALID 기록에서 사용자별 최고 기록을 고른다 (distinct on user_id, best_wave desc, created_at)
create index ranking_runs_valid_user_best_idx
    on ranking_runs (user_id, best_wave desc, created_at)
    where status = 'VALID';
