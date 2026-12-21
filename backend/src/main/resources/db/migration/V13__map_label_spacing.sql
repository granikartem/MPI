-- Разводим подписи на схеме маршрутов: Camp Forlorn Hope сдвигается восточнее,
-- чтобы не пересекаться с Camp McCarran (координаты условной карты 0..100).
update checkpoint set map_x = 90, map_y = 50 where code = 'CAMP_FORLORN_HOPE';
