package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.*;

import java.util.random.RandomGenerator;

/** Positions and sprite sizes are fractions of the current GUI dimensions. */
final class CatMotion {
	private final double size;
	private final double imageAspect;
	private double vx;
	private double vy;
	private double screenAspect;
	private double entryTime;
	private double lifetime;
	private double retreatTime;
	private double retreatX;
	private double retreatY;
	private boolean exitHorizontally;
	private boolean exitAtStart;

	double x;
	double y;
	double width;
	double height;

	CatMotion(RandomGenerator random, double imageAspect, double screenAspect) {
		this.imageAspect = imageAspect;
		this.size = random.nextDouble(MIN_SIZE, MAX_SIZE);
		resize(screenAspect);
		double speed = SPEED * random.nextDouble(MIN_SPEED_MULTIPLIER, MAX_SPEED_MULTIPLIER);
		double angle = random.nextDouble(-MAX_ENTRY_ANGLE, MAX_ENTRY_ANGLE);
		double inward = Math.cos(angle) * speed;
		double tangent = Math.sin(angle) * speed;
		int edge = random.nextInt(4);
		switch (edge) {
			case 0 -> {
				this.vx = inward;
				this.vy = tangent;
				this.y = random.nextDouble() * (1 - this.height);
			}
			case 1 -> {
				this.vx = -inward;
				this.vy = tangent;
				this.x = 1 - this.width;
				this.y = random.nextDouble() * (1 - this.height);
			}
			case 2 -> {
				this.vx = tangent;
				this.vy = inward;
				this.x = random.nextDouble() * (1 - this.width);
			}
			default -> {
				this.vx = tangent;
				this.vy = -inward;
				this.x = random.nextDouble() * (1 - this.width);
				this.y = 1 - this.height;
			}
		}
		this.entryTime = edge < 2 ? this.width / inward : this.height / (inward * screenAspect);
		move(-this.entryTime);
		this.lifetime = random.nextDouble(MIN_LIFETIME_SECONDS, MAX_LIFETIME_SECONDS);
	}

	void resize(double aspect) {
		if (this.screenAspect == aspect) return;
		this.screenAspect = aspect;
		double proportion = Math.sqrt(this.imageAspect / aspect);
		double w = this.size * proportion;
		double h = this.size / proportion;
		double fit = Math.min(1, MAX_AXIS_FRACTION / Math.max(w, h));
		this.width = w * fit;
		this.height = h * fit;
	}

	void advance(double seconds) {
		if (this.lifetime > 0) {
			double travel = Math.min(seconds, this.lifetime);
			bounce(travel);
			this.lifetime -= travel;
			seconds -= travel;
			if (this.lifetime > 0) return;
			this.retreatX = this.x;
			this.retreatY = this.y;
			// Retreat through the nearest edge, accounting for the viewport aspect.
			this.exitHorizontally = Math.min(this.x + this.width, 1 - this.x) * this.screenAspect
				<= Math.min(this.y + this.height, 1 - this.y);
			this.exitAtStart = this.exitHorizontally ? this.x + this.width / 2 < 0.5 : this.y + this.height / 2 < 0.5;
		}
		this.retreatTime = Math.min(FADE_SECONDS, this.retreatTime + seconds);
		double fraction = this.retreatTime / FADE_SECONDS;
		if (this.exitHorizontally) {
			this.x = interpolate(this.retreatX, this.exitAtStart ? -this.width : 1, fraction);
		} else {
			this.y = interpolate(this.retreatY, this.exitAtStart ? -this.height : 1, fraction);
		}
	}

	private void bounce(double seconds) {
		if (this.entryTime > 0) {
			double travel = Math.min(seconds, this.entryTime);
			move(travel);
			this.entryTime -= travel;
			seconds -= travel;
			if (this.entryTime > 0) return;
		}
		while (seconds > 0) {
			this.x = Math.clamp(this.x, 0, 1 - this.width);
			this.y = Math.clamp(this.y, 0, 1 - this.height);
			double horizontal = timeToWall(this.x, this.width, this.vx);
			double vertical = timeToWall(this.y, this.height, this.vy * this.screenAspect);
			double collision = Math.min(horizontal, vertical);
			double travel = Math.min(seconds, collision);
			move(travel);
			if (collision > seconds) return;
			seconds -= travel;
			if (horizontal == collision) this.vx = -this.vx;
			if (vertical == collision) this.vy = -this.vy;
		}
	}

	double opacity() {
		return 1 - this.retreatTime / FADE_SECONDS;
	}

	private void move(double seconds) {
		this.x += this.vx * seconds;
		this.y += this.vy * this.screenAspect * seconds;
	}

	private static double timeToWall(double position, double size, double velocity) {
		if (velocity == 0) return Double.POSITIVE_INFINITY;
		return ((velocity < 0 ? 0 : 1 - size) - position) / velocity;
	}

	private static double interpolate(double start, double end, double fraction) {
		return start + (end - start) * fraction;
	}
}
