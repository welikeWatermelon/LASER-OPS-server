-- 무기·적·스테이지 스탯을 버전별로 보관한다 (CFG-01)
-- published_at이 비었거나 미래면 아직 배포 전
-- 행의 JSON이 배열이 아니면 매 요청이 500이 되므로 DB에서 먼저 막는다 (필드 검사는 배포 기능을 만들 때 추가)
create table game_configs (
    version      integer     primary key check (version > 0),
    weapons      jsonb       not null check (jsonb_typeof(weapons) = 'array'),
    enemies      jsonb       not null check (jsonb_typeof(enemies) = 'array'),
    stages       jsonb       not null default '[]'::jsonb check (jsonb_typeof(stages) = 'array'),
    published_at timestamptz,
    created_at   timestamptz not null default now()
);
