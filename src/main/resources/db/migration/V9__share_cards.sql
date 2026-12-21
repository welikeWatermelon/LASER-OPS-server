-- 결과 카드 공유 링크 (DUEL-06). 경기마다 하나. 짧은 코드로 공개 페이지를 연다
create table share_cards (
    id         varchar(16) primary key,
    match_id   uuid        not null unique references matches (id),
    created_at timestamptz not null,
    view_count integer     not null default 0
);
