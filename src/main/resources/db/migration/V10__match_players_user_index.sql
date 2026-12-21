-- 둘의 전적(headToHead)을 사람 기준으로 찾는다. 경기마다 두 번 불린다
create index match_players_user_idx on match_players (user_id, match_id);
