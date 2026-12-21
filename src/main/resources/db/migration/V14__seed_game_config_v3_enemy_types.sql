-- 게임 설정 v3: 적 4종(원거리·돌격·탱커·보스, spec SGL-01)과 스토리 챕터 1 재구성 (2026-12-22 결정).
-- 적 행동 값·점수·스테이지 구성·브리핑은 **기획 확정 전 임시 값**이다. 정해지면 새 버전으로 바꾼다.
-- 랭킹 점수 기준(points·hp)이 v1·v2와 달라지므로 랭킹 시즌을 끊는다 (ranking.md "점수 비교 가능성")
insert into game_configs (version, weapons, enemies, stages, published_at)
select 3, weapons,
       '[
         {"code": "DUMMY",   "name": "정찰 드론",  "hp": 100,  "radiusM": 0.3,  "points": 100,
          "role": "DRONE",   "speedMps": 0.22, "stopDistanceM": 2.0, "attackEveryMs": 3000, "attackDamage": 10, "attackWarnMs": 700,  "rankingWeight": 5},
         {"code": "RANGED",  "name": "저격 드론",  "hp": 100,  "radiusM": 0.3,  "points": 200,
          "role": "RANGED",  "speedMps": 0.15, "stopDistanceM": 4.0, "attackEveryMs": 4000, "attackDamage": 15, "attackWarnMs": 1200, "rankingWeight": 2},
         {"code": "CHARGER", "name": "돌격 드론",  "hp": 100,  "radiusM": 0.35, "points": 150,
          "role": "CHARGER", "speedMps": 0.9,  "stopDistanceM": 1.2, "attackEveryMs": 2000, "attackDamage": 20, "attackWarnMs": 500,  "rankingWeight": 3},
         {"code": "TANK",    "name": "중장갑 드론", "hp": 400,  "radiusM": 0.5,  "points": 400,
          "role": "TANK",    "speedMps": 0.12, "stopDistanceM": 2.0, "attackEveryMs": 3500, "attackDamage": 25, "attackWarnMs": 900,  "rankingWeight": 1},
         {"code": "BOSS",    "name": "지휘 기체",  "hp": 2000, "radiusM": 0.8,  "points": 3000,
          "role": "BOSS",    "speedMps": 0.08, "stopDistanceM": 3.0, "attackEveryMs": 2500, "attackDamage": 20, "attackWarnMs": 1000, "rankingWeight": 0}
       ]'::jsonb,
       '[
         {"code": "1-1", "chapter": 1, "order": 1, "name": "첫 출격",
          "briefing": "도심에 정찰 드론이 나타났다. 화면 가운데 조준점을 드론에 맞추고 쏴라. 첫 임무다.",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 3}]}, {"enemies": [{"code": "DUMMY", "count": 4}]}]},
         {"code": "1-2", "chapter": 1, "order": 2, "name": "저격 경보",
          "briefing": "멀리서 멈춰 쏘는 저격 드론이 섞여 있다. 빨간 경고가 뜨면 곧 맞는다. 먼저 처리하라.",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 3}]},
                    {"enemies": [{"code": "DUMMY", "count": 2}, {"code": "RANGED", "count": 2}]},
                    {"enemies": [{"code": "RANGED", "count": 3}]}]},
         {"code": "1-3", "chapter": 1, "order": 3, "name": "돌격 신호",
          "briefing": "빠르게 달려드는 돌격 드론이 온다. 가까이 붙기 전에 떨어뜨려라.",
          "waves": [{"enemies": [{"code": "CHARGER", "count": 2}]},
                    {"enemies": [{"code": "DUMMY", "count": 3}, {"code": "CHARGER", "count": 2}]},
                    {"enemies": [{"code": "CHARGER", "count": 3}, {"code": "RANGED", "count": 1}]}]},
         {"code": "1-4", "chapter": 1, "order": 4, "name": "철갑 부대",
          "briefing": "장갑이 두꺼운 중장갑 드론은 네 발을 맞아야 쓰러진다. 장전 타이밍을 조심하라.",
          "waves": [{"enemies": [{"code": "TANK", "count": 1}, {"code": "DUMMY", "count": 2}]},
                    {"enemies": [{"code": "TANK", "count": 1}, {"code": "CHARGER", "count": 2}]},
                    {"enemies": [{"code": "TANK", "count": 2}, {"code": "RANGED", "count": 2}]}]},
         {"code": "1-5", "chapter": 1, "order": 5, "name": "지휘 기체",
          "briefing": "드론 부대를 움직이는 지휘 기체를 찾았다. 호위를 정리하고 지휘 기체를 격추하라.",
          "waves": [{"enemies": [{"code": "DUMMY", "count": 3}, {"code": "CHARGER", "count": 2}]},
                    {"enemies": [{"code": "BOSS", "count": 1}]}]}
       ]'::jsonb,
       -- 2026-12-22 04:00 KST
       '2026-12-21T19:00:00Z'
from game_configs where version = 2;

do $$
begin
    if not exists (select 1 from game_configs where version = 3) then
        raise exception 'V14: 게임 설정 v3(적 4종)를 만들지 못했습니다 (v2 없음)';
    end if;
end $$;

-- 점수 기준이 바뀌므로 지금까지의 랭킹 기록을 정리한다 (출시 전이라서만 이렇게 한다.
-- 운영 데이터가 생긴 뒤에는 시드 마이그레이션에서 지우지 않고 시즌(TimeAttack.SEASON_MIN_CONFIG_VERSION)만 올린다)
delete from ranking_runs;
