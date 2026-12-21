-- 1:1 대결 결과 (DUEL-04). 경기가 끝나면 한 번 쓴다. 진행 중 상태는 서버 메모리에 있다
create table matches (
    id             uuid        primary key,
    mode           varchar(16) not null check (mode in ('DUEL')),
    room_code      varchar(4)  not null,
    config_version integer     not null,
    best_of        integer     not null,
    round_seconds  integer     not null,
    even_footing   boolean     not null,
    wager_text     varchar(200) not null default '',
    -- 비기면 null
    winner_user_id uuid        references users (id),
    end_reason     varchar(16) not null check (end_reason in ('KO', 'TIME', 'FORFEIT')),
    started_at     timestamptz not null,
    ended_at       timestamptz not null
);

create table match_players (
    match_id    uuid        not null references matches (id),
    user_id     uuid        not null references users (id),
    team_no     integer     not null,
    weapon_code varchar(32) not null,
    -- 이긴 판 수
    score       integer     not null,
    kills       integer     not null,
    deaths      integer     not null,
    hits        integer     not null,
    shots       integer     not null,
    primary key (match_id, user_id)
);
