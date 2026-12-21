-- 무기·적·스테이지 스탯을 버전별로 보관한다 (CFG-01)
-- published_at이 비었거나 미래면 아직 배포 전
create table game_configs (
    version      integer     primary key check (version > 0),
    weapons      jsonb       not null,
    enemies      jsonb       not null,
    stages       jsonb       not null default '[]'::jsonb,
    published_at timestamptz,
    created_at   timestamptz not null default now()
);

create index game_configs_published_idx on game_configs (published_at desc, version desc)
    where published_at is not null;
