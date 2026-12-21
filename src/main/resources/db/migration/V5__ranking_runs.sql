-- 싱글 랭킹 모드 기록 (SGL-04). 앱이 낸 기록을 검사해서 VALID / SUSPECT로 저장한다
create table ranking_runs (
    id                uuid        primary key,
    user_id           uuid        not null references users (id),
    -- 앱이 만든 기록 id. 오프라인 재전송으로 같은 기록이 두 번 저장되지 않게 한다
    client_run_id     uuid        not null,
    config_version    integer     not null check (config_version >= 0),
    weapon_code       varchar(32) not null,
    best_wave         integer     not null check (best_wave >= 0),
    score             integer     not null check (score >= 0),
    play_ms           bigint      not null check (play_ms > 0),
    shots             integer     not null check (shots >= 0),
    kills             integer     not null check (kills >= 0),
    wave_durations_ms jsonb       not null check (jsonb_typeof(wave_durations_ms) = 'array'),
    status            varchar(16) not null check (status in ('VALID', 'SUSPECT')),
    -- 의심 사유. 앱에는 알려주지 않고 서버에서만 본다
    suspect_reasons   jsonb       not null default '[]'::jsonb,
    created_at        timestamptz not null,
    unique (user_id, client_run_id)
);

-- 랭킹 조회용 인덱스는 조회 쿼리를 만들 때 그 쿼리에 맞춰 추가한다
