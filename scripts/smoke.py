import http.cookiejar
import json
import urllib.error
import urllib.request
import uuid


BASE_URL = "http://localhost:8080/api"
PASSWORD = "catpassword1"


class Client:
    def __init__(self):
        self.cookies = http.cookiejar.CookieJar()
        self.open = urllib.request.build_opener(
            urllib.request.HTTPCookieProcessor(self.cookies)
        )
        self.csrf = None

    def call(self, path, body=None):
        headers = {}
        request_body = None

        if body is not None:
            headers["Content-Type"] = "application/json"
            request_body = json.dumps(body).encode()
            if self.csrf:
                headers["X-CSRF-Token"] = self.csrf

        request = urllib.request.Request(
            BASE_URL + path,
            data=request_body,
            headers=headers,
        )

        try:
            with self.open.open(request) as response:
                value = json.load(response)
        except urllib.error.HTTPError as error:
            message = error.read().decode()
            raise AssertionError(f"{path}: {error.code} {message}") from error

        if isinstance(value, dict) and "csrfToken" in value:
            self.csrf = value["csrfToken"]
        return value


def register_players(clients, names):
    for client, name in zip(clients, names):
        client.call("/auth/register", {"username": name, "password": PASSWORD})
        assert client.call("/me")["balance"] == 1000


def find_empty_table(client):
    tables = client.call("/tables")
    table = next((item for item in tables if item["occupied"] == 0), None)
    assert table, "Для проверки нужен свободный тестовый стол"
    return table["id"]


def reject_action_out_of_turn(clients, state, names):
    hand = state["hand"]
    wrong_turn = next(
        player for player in state["players"]
        if player["seat_no"] != hand["turn_seat"]
    )
    wrong_client = clients[names.index(wrong_turn["username"])]

    try:
        wrong_client.call(f"/hands/{hand['id']}/actions", {"type": "FOLD"})
    except AssertionError as error:
        assert "409" in str(error) and "NOT_YOUR_TURN" in str(error)
    else:
        raise AssertionError("Ход вне очереди принят")


def play_hand(clients, names, table_id):
    for _ in range(24):
        state = clients[0].call(f"/tables/{table_id}/state")
        if not state["hand"]:
            return

        active_player = next(
            player for player in state["players"]
            if player["seat_no"] == state["hand"]["turn_seat"]
        )
        current_client = clients[names.index(active_player["username"])]
        player_state = current_client.call(f"/tables/{table_id}/state")
        assert player_state["actions"]

        action = "CHECK" if "CHECK" in player_state["actions"] else "CALL"
        current_client.call(
            f"/hands/{state['hand']['id']}/actions",
            {"type": action},
        )

    raise AssertionError("Раздача не завершилась")


def main():
    suffix = uuid.uuid4().hex[:8]
    names = [f"cat_a_{suffix}", f"cat_b_{suffix}"]
    clients = [Client(), Client()]
    register_players(clients, names)
    table_id = find_empty_table(clients[0])
    for client in clients:
        client.call(f"/tables/{table_id}/join", {})

    state = clients[0].call(f"/tables/{table_id}/state")
    assert state["hand"] and len(state["hole"]) == 2
    assert len(clients[1].call(f"/tables/{table_id}/state")["hole"]) == 2
    assert all("card_code" not in player for player in state["players"])

    reject_action_out_of_turn(clients, state, names)
    play_hand(clients, names, table_id)

    histories = [client.call("/me/hands") for client in clients]
    assert all(len(history) == 1 for history in histories)
    assert histories[0][0]["delta"] + histories[1][0]["delta"] == 0

    result = clients[0].call(f"/tables/{table_id}/state")["lastResult"]
    assert result and result["board"]
    assert all("combination" in player for player in result["players"])

    for client in clients:
        client.call(f"/tables/{table_id}/leave", {})

    print("OK: регистрация, посадка, закрытые карты, ход, выплаты и история")


if __name__ == "__main__":
    main()
