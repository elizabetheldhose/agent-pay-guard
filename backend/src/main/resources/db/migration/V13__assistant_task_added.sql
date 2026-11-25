-- What an assistant task itself put in the cart: its own add/raise tool calls plus additions the user approved.
-- A task's payment covers exactly these quantities (never lines that were already in the cart when it started,
-- never anything the user added by hand while it ran). Mirrors assistant_task_baseline, which records the opposite.
CREATE TABLE assistant_task_added (
    task_id UUID NOT NULL REFERENCES assistant_task(id),
    product_id BIGINT NOT NULL REFERENCES product(id),
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (task_id, product_id)
);
