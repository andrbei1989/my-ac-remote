package md.andrbei.myac;

import java.io.IOException;

/** Канал до кондиционера: домашняя сеть или облако. */
interface Link {
    /** Отправляет кадр и ждёт состояние (group < 0) или группу данных. null - блок не ответил. */
    byte[] ask(byte[] frame, int group) throws IOException;

    void close();
}
