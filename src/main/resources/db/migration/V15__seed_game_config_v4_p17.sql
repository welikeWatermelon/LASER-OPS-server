-- 게임 설정 v4: 지금 무기를 P17 권총(17발)으로 (2026-12-22 영준님 결정. 무기마다 탄창이 다르고, 지금 권총은 17발)
-- 적·스테이지는 v3 그대로. 피해·연사·장전 시간도 그대로다.
-- 탄창이 바뀌면 장전 횟수가 달라져 랭킹 점수 기준이 바뀌므로 랭킹 시즌을 v4부터 다시 시작한다
insert into game_configs (version, weapons, enemies, stages, published_at)
select 4,
       '[{"code": "P17", "name": "P17 권총", "damage": 100, "rpm": 300, "magazineSize": 17, "reloadMs": 1500}]'::jsonb,
       enemies,
       stages,
       -- 2026-12-22 13:00 KST
       '2026-12-22T04:00:00Z'
from game_configs where version = 3;

do $$
begin
    if not exists (select 1 from game_configs where version = 4) then
        raise exception 'V15: 게임 설정 v4(P17 권총)를 만들지 못했습니다 (v3 없음)';
    end if;
end $$;

-- 출시 전이라 지금까지의 랭킹 기록을 정리한다 (운영 데이터가 생긴 뒤에는 지우지 않고 시즌만 올린다. V14 참고)
delete from ranking_runs;
