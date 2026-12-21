-- 계정과 refresh token (AUTH-01)

create table users (
    id         uuid        primary key,
    nickname   varchar(20) not null unique,
    is_guest   boolean     not null,
    created_at timestamptz not null,
    deleted_at timestamptz
);

-- refresh token은 원문 대신 SHA-256 해시만 저장한다.
-- family_id: 한 번의 로그인에서 회전으로 이어진 토큰 묶음. 이미 쓴 토큰이 다시 오면 묶음 전체를 무효로 만든다.
create table refresh_tokens (
    id         uuid        primary key,
    user_id    uuid        not null references users (id),
    family_id  uuid        not null,
    token_hash char(64)    not null unique,
    expires_at timestamptz not null,
    created_at timestamptz not null,
    revoked_at timestamptz
);

create index refresh_tokens_family_idx on refresh_tokens (family_id);
create index refresh_tokens_user_idx on refresh_tokens (user_id);
