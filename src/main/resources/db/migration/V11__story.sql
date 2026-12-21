-- 스토리 모드 (SGL-02). 스테이지 정의는 game_configs.stages, 진행도와 낸 결과는 여기

-- 사람마다 스테이지별 가장 좋은 기록 (VALID 결과만 반영)
create table story_progress (
    user_id      uuid        not null references users (id),
    stage_code   varchar(32) not null,
    stars        smallint    not null check (stars between 1 and 3),
    best_time_ms bigint      not null check (best_time_ms > 0),
    cleared_at   timestamptz not null,
    updated_at   timestamptz not null,
    primary key (user_id, stage_code)
);

-- 앱이 낸 스테이지 결과. 오프라인에서 쌓았다 다시 보내도 한 번만 저장한다
create table story_results (
    id                uuid        primary key,
    user_id           uuid        not null references users (id),
    client_result_id  uuid        not null,
    config_version    integer     not null check (config_version >= 1),
    stage_code        varchar(32) not null,
    weapon_code       varchar(32) not null,
    cleared           boolean     not null,
    stars             smallint    not null check (stars between 0 and 3),
    play_ms           bigint      not null check (play_ms > 0),
    shots             integer     not null check (shots >= 0),
    hits              integer     not null check (hits >= 0),
    kills             integer     not null check (kills >= 0),
    hp_left           integer     not null check (hp_left >= 0),
    max_hp            integer     not null check (max_hp > 0),
    wave_durations_ms jsonb       not null check (jsonb_typeof(wave_durations_ms) = 'array'),
    status            varchar(16) not null check (status in ('VALID', 'SUSPECT')),
    suspect_reasons   jsonb       not null default '[]'::jsonb,
    -- 이 결과로 새로 열린 스테이지 (재전송 때 같은 답을 주려고 남긴다)
    unlocked          jsonb       not null default '[]'::jsonb,
    created_at        timestamptz not null,
    unique (user_id, client_result_id)
);

-- 임시 스토리 구성: 챕터 1, 스테이지 5개 (기획에서 적·스테이지가 정해지면 새 버전으로 바꾼다)
insert into game_configs (version, weapons, enemies, stages, published_at)
select 2, weapons, enemies,
       '[
         {"code": "1-1", "chapter": 1, "order": 1, "name": "첫 출격",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 3}]}]},
         {"code": "1-2", "chapter": 1, "order": 2, "name": "둘러싸임",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 3}]}, {"enemies": [{"code": "DUMMY", "count": 4}]}]},
         {"code": "1-3", "chapter": 1, "order": 3, "name": "쉬지 않는 적",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 4}]}, {"enemies": [{"code": "DUMMY", "count": 5}]}]},
         {"code": "1-4", "chapter": 1, "order": 4, "name": "버티기",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 4}]}, {"enemies": [{"code": "DUMMY", "count": 5}]},
                    {"enemies": [{"code": "DUMMY", "count": 6}]}]},
         {"code": "1-5", "chapter": 1, "order": 5, "name": "마지막 방어선",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 5}]}, {"enemies": [{"code": "DUMMY", "count": 6}]},
                    {"enemies": [{"code": "DUMMY", "count": 8}]}]}
       ]'::jsonb,
       '2026-12-21T12:00:00Z'
from game_configs where version = 1;

-- v1이 없으면 위 insert가 조용히 아무것도 안 넣으므로 확인한다
do $$
begin
    if not exists (select 1 from game_configs where version = 2) then
        raise exception 'V11: 게임 설정 v2(스토리 임시 구성)를 만들지 못했습니다 (v1 없음)';
    end if;
end $$;
