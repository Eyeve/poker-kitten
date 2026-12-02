const app = document.querySelector('#app');
const notice = document.querySelector('#notice');

let me = null;
let page = 'home';
let tableId = null;
let refresh = null;
let lastResultId = null;
let offline = false;

const esc = value => String(value ?? '').replace(/[&<>"']/g, character => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;'
}[character]));

async function api(path, method = 'GET', body) {
    const headers = {};

    if (body) headers['Content-Type'] = 'application/json';
    if (method !== 'GET' && me) headers['X-CSRF-Token'] = me.csrfToken;

    const response = await fetch('/api' + path, {
        method,
        headers,
        body: body ? JSON.stringify(body) : undefined,
        credentials: 'same-origin'
    });

    let data;
    try {
        data = await response.json();
    } catch {
        throw Error('Сервер не ответил');
    }

    if (!response.ok) throw Error(data.message || 'Ошибка запроса');
    return data;
}

function showError(error) {
    notice.textContent = error.message;
    notice.classList.add('show');
    setTimeout(() => notice.classList.remove('show'), 4500);
}

function showIdentity() {
    document.querySelector('#logout').hidden = !me;

    const balance = document.querySelector('#balance');
    balance.hidden = !me;
    balance.textContent = me ? `Баланс: ${me.balance} ●` : '';
}

async function loadMe() {
    try {
        me = await api('/me');
    } catch {
        me = null;
    }
    showIdentity();
}

function setPage(nextPage) {
    page = nextPage;
    tableId = null;

    if (refresh) {
        clearInterval(refresh);
        refresh = null;
    }

    render();
}

document.querySelectorAll('[data-page]').forEach(button => {
    button.onclick = () => setPage(button.dataset.page);
});

document.querySelector('.brand').onclick = event => {
    event.preventDefault();
    setPage('home');
};

document.querySelector('#logout').onclick = async () => {
    try {
        await api('/auth/logout', 'POST');
        me = null;
        showIdentity();
        setPage('home');
    } catch (error) {
        showError(error);
    }
};

function render() {
    if (page === 'home') home();
    else if (page === 'auth') auth();
    else if (page === 'lobby') lobby();
    else if (page === 'table') showTable();
    else if (page === 'history') history();
    else rules();
}

function home() {
    app.innerHTML = `
        <section class="hero">
            <h1>Покер с котятами 🐾</h1>
            <p>Texas Hold'em на виртуальные фишки. Соберите друзей и сыграйте раздачу.</p>
            <button id="go">${me ? 'Открыть лобби' : 'Начать игру'}</button>
        </section>`;

    document.querySelector('#go').onclick = () => setPage(me ? 'lobby' : 'auth');
}

let authMode = 'register';

function auth() {
    if (me) {
        setPage('lobby');
        return;
    }

    const registering = authMode === 'register';
    app.innerHTML = `
        <section class="panel auth stack">
            <h2>${registering ? 'Регистрация' : 'Вход'}</h2>
            <form id="authForm" class="stack">
                <label>
                    Имя игрока
                    <input name="username" autocomplete="username" minlength="3" maxlength="32" required>
                </label>
                <label>
                    Пароль
                    <input name="password" type="password"
                        autocomplete="${registering ? 'new-password' : 'current-password'}"
                        minlength="8" required>
                </label>
                <button>${registering ? 'Создать аккаунт' : 'Войти'}</button>
            </form>
            <button class="link" id="switch">
                ${registering ? 'Уже есть аккаунт? Войти' : 'Нет аккаунта? Зарегистрироваться'}
            </button>
        </section>`;

    document.querySelector('#switch').onclick = () => {
        authMode = registering ? 'login' : 'register';
        auth();
    };

    document.querySelector('#authForm').onsubmit = async event => {
        event.preventDefault();
        const form = new FormData(event.target);

        try {
            me = await api('/auth/' + authMode, 'POST', {
                username: form.get('username'),
                password: form.get('password')
            });
            showIdentity();
            setPage('lobby');
        } catch (error) {
            showError(error);
        }
    };
}

async function lobby() {
    if (!me) {
        setPage('auth');
        return;
    }

    app.innerHTML = '<h1>Лобби</h1><p>Загружаем столы...</p>';

    try {
        await loadMe();
        const tables = await api('/tables');
        app.innerHTML = `
            <div class="row">
                <h1>Лобби 🐾</h1>
                <div>
                    Свободные фишки: <strong>${me.balance}</strong>
                    <button id="refill" ${me.refillAvailable ? '' : 'disabled'}>Пополнить бесплатно</button>
                </div>
            </div>
            ${me.seatedTableId ? '<p><button id="backToTable">Вернуться к своему столу</button></p>' : ''}
            <div class="grid">
                ${tables.map(table => `
                    <div class="card">
                        <h3>${esc(table.name)}</h3>
                        <p>Места: ${table.occupied}/6</p>
                        <p>Блайнды: ${table.small_blind}/${table.big_blind}</p>
                        <p>Вход: ${table.buy_in} фишек</p>
                        <button data-join="${table.id}"
                            ${me.seatedTableId || table.occupied >= 6 || me.balance < table.buy_in ? 'disabled' : ''}>
                            Сесть за стол
                        </button>
                    </div>`).join('')}
            </div>`;

        if (me.seatedTableId) {
            document.querySelector('#backToTable').onclick = () => openTable(me.seatedTableId);
        }

        document.querySelector('#refill').onclick = async () => {
            try {
                me = await api('/me/refill', 'POST');
                lobby();
            } catch (error) {
                showError(error);
            }
        };

        document.querySelectorAll('[data-join]').forEach(button => {
            button.onclick = async () => {
                try {
                    const table = tables.find(item => item.id === Number(button.dataset.join));
                    const confirmed = confirm(
                        `Сесть за стол «${table.name}»? Вход: ${table.buy_in} фишек. ` +
                        `Баланс после входа: ${me.balance - table.buy_in} фишек.`
                    );
                    if (!confirmed) return;

                    const state = await api(`/tables/${button.dataset.join}/join`, 'POST');
                    openTable(state.table.id);
                } catch (error) {
                    showError(error);
                }
            };
        });
    } catch (error) {
        showError(error);
    }
}

function openTable(id) {
    page = 'table';
    tableId = id;
    loadMe();
    showTable();
    refresh = setInterval(() => {
        if (page === 'table') showTable(true);
    }, 2000);
}

function card(code) {
    if (!code) return '<span class="playing-card">?</span>';

    const suit = { S: '♠', H: '♥', D: '♦', C: '♣' }[code[1]];
    const color = 'HD'.includes(code[1]) ? 'red' : '';
    return `<span class="playing-card ${color}">${esc(code[0])}${suit}</span>`;
}

async function showTable(quiet = false) {
    if (!tableId) return;

    try {
        const state = await api(`/tables/${tableId}/state`);
        if (offline) {
            offline = false;
            notice.classList.remove('show');
        }

        const hand = state.hand;
        const ownSeat = state.mySeat;
        if (!quiet) app.innerHTML = '<p>Загрузка...</p>';

        let content = `
            <div class="row">
                <h1>Стол «${esc(state.table.name)}»</h1>
                <div>
                    Блайнды ${state.table.small_blind}/${state.table.big_blind}
                    <button id="leave" ${ownSeat ? '' : 'disabled'}>
                        ${ownSeat ? 'Выйти из-за стола' : 'Место освобождено'}
                    </button>
                </div>
            </div>`;

        if (hand) {
            const seconds = hand.turn_deadline_at
                ? Math.max(0, Math.ceil((new Date(hand.turn_deadline_at).getTime() - Date.now()) / 1000))
                : 0;

            content += `
                <div class="table">
                    <h2>${esc(hand.phase)} · Банк ${hand.pot}</h2>
                    <p>Общие карты</p>
                    <div class="cards">
                        ${state.board.map(card).join('') || '<span class="muted">Карты ещё не открыты</span>'}
                    </div>
                    <div class="seat-list">
                        ${state.players.map(player => `
                            <div class="seat ${player.seat_no === hand.turn_seat ? 'turn' : ''}">
                                ${esc(player.username)} · ${player.stack ?? 0} фишек
                                ${player.folded ? '· сбросил' : ''}
                                ${player.all_in ? '· all-in' : ''}
                                ${player.seat_no === hand.turn_seat ? `· ход ${seconds} с` : ''}
                            </div>`).join('')}
                    </div>
                </div>
                <div class="panel">
                    <h3>Мои карты ${ownSeat ? `· стек ${ownSeat.stack}` : ''}</h3>
                    <div class="cards">
                        ${state.hole.map(card).join('') || '<span class="muted">Вы наблюдаете за столом</span>'}
                    </div>
                    <p class="muted">
                        Текущая ставка: ${hand.current_bet}.
                        ${hand.turn_seat ? `Ход игрока на месте ${hand.turn_seat}` : ''}
                    </p>
                    <div class="actions">
                        ${state.actions.map(action => `
                            <button data-action="${action}">
                                ${{
                                    FOLD: 'Сбросить',
                                    CHECK: 'Пропустить',
                                    CALL: 'Уравнять',
                                    BET: 'Поставить',
                                    RAISE: 'Повысить'
                                }[action]}
                            </button>`).join('')}
                    </div>
                </div>`;
        } else {
            content += '<div class="panel"><p>Ожидание игроков или следующей раздачи.</p></div>';

            if (state.lastResult) {
                lastResultId = state.lastResult.id;
                content += `
                    <section class="panel result">
                        <h2>Последняя раздача</h2>
                        <p>Банк: ${state.lastResult.pot}</p>
                        <div class="cards">${state.lastResult.board.map(card).join('')}</div>
                        ${state.lastResult.players.map(player => {
                            const delta = player.payout - player.contributed;
                            const sign = delta >= 0 ? '+' : '';
                            return `<p>
                                ${esc(player.username)}: ${sign}${delta} фишек
                                ${player.folded ? '· сбросил' : ''}
                                ${player.combination ? `· ${esc(player.combination)}` : ''}
                            </p>`;
                        }).join('')}
                        <p>Открытые карты:
                            ${state.lastResult.shownCards.map(openCard => {
                                const player = state.lastResult.players.find(
                                    item => item.user_id === openCard.owner_user_id
                                );
                                return `${esc(player?.username || '')} ${card(openCard.card_code)}`;
                            }).join(' ')}
                        </p>
                    </section>`;
            }
        }

        app.innerHTML = content;
        document.querySelector('#leave').onclick = async () => {
            try {
                const result = await api(`/tables/${tableId}/leave`, 'POST');
                if (result.deferred) {
                    showError(Error('Выход выполнится после раздачи'));
                } else {
                    await loadMe();
                    setPage('lobby');
                }
            } catch (error) {
                showError(error);
            }
        };

        document.querySelectorAll('[data-action]').forEach(button => {
            button.onclick = async () => {
                const type = button.dataset.action;
                let raiseTo = null;

                if (type === 'BET' || type === 'RAISE') {
                    const promptText = `Итоговая ставка в этом круге: от ${state.minRaiseTo} ` +
                        `до ${state.maxRaiseTo} фишек (меньше минимума допустимо только при all-in):`;
                    const value = prompt(promptText, state.minRaiseTo);
                    if (value === null) return;

                    raiseTo = Number(value);
                    if (!Number.isInteger(raiseTo) || raiseTo < state.minRaiseTo || raiseTo > state.maxRaiseTo) {
                        showError(Error(`Введите целое число от ${state.minRaiseTo} до ${state.maxRaiseTo}`));
                        return;
                    }
                }

                try {
                    await api(`/hands/${hand.id}/actions`, 'POST', { type, raiseTo });
                    showTable();
                } catch (error) {
                    showError(error);
                    showTable();
                }
            };
        });
    } catch (error) {
        if (quiet) {
            if (!offline) {
                offline = true;
                notice.textContent = 'Соединение потеряно';
                notice.classList.add('show');
            }
        } else {
            showError(error);
        }
    }
}

async function history() {
    if (!me) {
        setPage('auth');
        return;
    }

    app.innerHTML = '<h1>История</h1><p>Загрузка...</p>';

    try {
        const hands = await api('/me/hands');
        app.innerHTML = `
            <h1>Мои раздачи</h1>
            ${hands.length ? `
                <div class="panel">
                    <table class="history">
                        <thead>
                            <tr><th>Дата</th><th>Стол</th><th>Результат</th><th>Изменение</th></tr>
                        </thead>
                        <tbody>
                            ${hands.map(hand => `
                                <tr>
                                    <td>${esc(new Date(hand.finished_at).toLocaleString('ru-RU'))}</td>
                                    <td>${esc(hand.table_name)}</td>
                                    <td>${hand.delta > 0 ? 'Выигрыш' : hand.delta < 0 ? 'Проигрыш' : 'Без изменений'}</td>
                                    <td class="${hand.delta >= 0 ? 'good' : 'bad'}">
                                        ${hand.delta >= 0 ? '+' : ''}${hand.delta}
                                    </td>
                                </tr>`).join('')}
                        </tbody>
                    </table>
                </div>` : '<p>Завершённых раздач пока нет.</p>'}`;
    } catch (error) {
        showError(error);
    }
}

function rules() {
    app.innerHTML = `
        <section class="panel">
            <h1>Правила Texas Hold’em</h1>
            <p>Каждый игрок получает две закрытые карты. На стол постепенно выкладываются пять общих карт: три карты флопа, затем тёрн и ривер.</p>
            <p>В каждом круге можно сбросить карты, пропустить ход, уравнять ставку или повысить её. На составление лучшей комбинации идут любые пять из семи доступных карт. Победитель получает банк. При равенстве банк делится.</p>
            <p>Игра идёт только на виртуальные фишки. Они не продаются и не обмениваются на деньги.</p>
        </section>`;
}

loadMe().then(render);
