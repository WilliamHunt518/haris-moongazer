#pragma once

#include "CoreMinimal.h"

/**
 * How a vehicle holds itself while it moves: how far it leans, and how fast its rotors turn. Only for the eye.
 *
 * HARIS says where a vehicle is and which way it points, and nothing here changes that. This guesses the rest from how it
 * moves. A fuller flight model would take the place of this class: see "Where a flight model would go" in unreal/README.md.
 */
class FAttitude
{
public:
	enum EKind { Air, Ground, Water, Helicopter, Jet };

	void Be(EKind InKind) { Kind = InKind; }

	/** Every frame: how it moves, in centimetres a second, and turns, in degrees a second, clockwise. */
	void Follow(const FVector& Going, double Yaw, double Swinging, double Seconds);

	/** For one that HARIS says the bank of, after Follow. */
	void Bank(double Degrees) { Roll = Degrees; }

	/** Nose up and right side down are positive, in degrees. Without the heading. */
	FRotator Lean() const { return FRotator(Pitch, 0, Roll); }

	/** Of the rotors, in degrees a second. */
	double Spin() const { return Rotors; }

private:
	EKind Kind = Air;
	FVector Was = FVector::ZeroVector; // its speed ahead, to the right and up, in metres a second
	FVector Gain = FVector::ZeroVector;
	double Pitch = 0;
	double Roll = 0;
	double Rotors = 0;
};
