-- 소셜 로그인 (AUTH-02·03·04). 계정 하나에 제공자마다 하나씩 연결한다
create table user_identities (
    id               uuid         primary key,
    user_id          uuid         not null references users (id),
    provider         varchar(16)  not null check (provider in ('APPLE', 'GOOGLE', 'KAKAO')),
    -- 제공자가 주는 사용자 id (id_token의 sub). 이메일 같은 다른 정보는 저장하지 않는다
    provider_user_id varchar(255) not null,
    created_at       timestamptz  not null,
    unique (provider, provider_user_id),
    unique (user_id, provider)
);

-- 닉네임은 대소문자만 다른 것도 같은 닉네임으로 본다 (Abc / abc)
create unique index users_nickname_lower_idx on users (lower(nickname));
