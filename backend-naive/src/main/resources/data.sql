MERGE INTO events (id, name, capacity, overbooking_limit, reserved_count, version)
KEY (id)
VALUES (1, 'Overbooking Policy Workshop', 100, 10, 0, 0);
